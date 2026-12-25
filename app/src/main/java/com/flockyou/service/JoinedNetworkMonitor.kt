package com.flockyou.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.JoinedNetworkAddresses as Addr
import java.io.File

/**
 * Watches the WiFi network the phone is joined to for network-layer man-in-the-middle
 * indicators: gateway identity, DNS servers and private DNS, captive portal / validation
 * state, security downgrade on roam or reconnect, HTTP proxy and VPN state.
 *
 * Strictly passive and local. Everything comes from what the OS already knows
 * (ConnectivityManager callbacks, LinkProperties, NetworkCapabilities, WifiInfo and, where
 * permitted, the kernel neighbour table). This class sends no packet: no probe, no DNS
 * query, no ARP request. Validation and captive-portal state are the results of Android's
 * own connectivity checks.
 *
 * What works where:
 *
 * | Check                                              | Sideload                          | System / OEM |
 * |----------------------------------------------------|-----------------------------------|--------------|
 * | Gateway IP, IPv6 router, DNS, private DNS          | yes                               | yes          |
 * | Validated / captive portal / partial connectivity  | yes                               | yes          |
 * | HTTP proxy / PAC, VPN went down                    | yes                               | yes          |
 * | Security downgrade, per-network memory             | yes, with location permission (*) | yes          |
 * | Move to an access point of an unfamiliar vendor    | yes, with location permission (*) | yes          |
 * | Gateway hardware address (ARP/NDP spoofing)        | Android 8/9 only                  | if the build's SELinux policy lets the app read the neighbour table |
 *
 * (*) SSID and BSSID are only readable with location permission and location switched on.
 * Without them the connection is still watched, but nothing is remembered between
 * connections and a reconnect to a weaker access point cannot be recognised.
 *
 * Not observable by an app at all: whether "always-on VPN" / "block connections without
 * VPN" is configured (only a VPN going down is seen), and a proxy that a web page or app
 * picks up outside the system network configuration.
 *
 * Findings are reported through [RogueWifiMonitor.reportAnomaly], so they share the WiFi
 * anomaly list, storage, alerts, automation broadcast and the WiFi security screen.
 */
class JoinedNetworkMonitor(
    context: Context,
    private val rogueWifiMonitor: RogueWifiMonitor,
    privileged: Boolean
) {
    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val analyzer = JoinedNetworkAnalyzer()
    private val neighbors = JoinedNetworkNeighbors(privileged)
    private val store = JoinedNetworkStore(File(appContext.filesDir, JoinedNetworkStore.FILE_NAME))

    init {
        // Access points joined on earlier runs, for the following-network exemption and the
        // "joined before" evidence of the forced-reconnection rule
        rogueWifiMonitor.joinedBssidLookup = { bssid, beforeMs -> store.wasJoinedBefore(bssid, beforeMs) }
        // Null = not remembered over restarts, so "never joined" cannot be claimed
        rogueWifiMonitor.joinedNameLookup = { ssid ->
            if (!enabled || !store.persist || store.holdWrites) null
            else JoinedNetworkStore.nameKeyFor(ssid)?.let { store.get(it) != null }
        }
        // This name joined through this vendor's access point before (evil-twin vendor check)
        rogueWifiMonitor.joinedVendorLookup = { ssid, bssid, beforeMs ->
            JoinedNetworkStore.keyFor(ssid, bssid)?.let(store::get)?.let { it.firstSeenMs in 1 until beforeMs } ?: false
        }
    }

    /** Follows the "Joined Network Interception" pattern toggle. */
    @Volatile var enabled: Boolean = true

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null

    // Touched on the handler thread only
    private class LinkState(var capabilities: NetworkCapabilities? = null, var link: LinkProperties? = null)
    private val links = HashMap<Long, LinkState>()
    private var activeHandle: Long? = null
    private val vpnNetworks = HashSet<Long>()

    /** In ephemeral mode nothing about joined networks is written to disk. */
    fun setEphemeralMode(ephemeral: Boolean) {
        store.setPersist(!ephemeral)
    }

    /** The stored privacy settings are not known yet: write nothing, delete nothing. */
    fun setWritesHeld(held: Boolean) {
        store.holdWrites = held
    }

    @Synchronized
    fun start() {
        if (thread != null) return
        val t = HandlerThread("JoinedNetworkMonitor").also { it.start() }
        val h = Handler(t.looper)
        thread = t
        handler = h
        links.clear()
        vpnNetworks.clear()
        activeHandle = null
        try {
            val wifi = newWifiCallback()
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi, h
            )
            wifiCallback = wifi

            val vpn = newVpnCallback()
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build(),
                vpn, h
            )
            vpnCallback = vpn
            h.postDelayed(pollRunnable, POLL_INTERVAL_MS)
            Log.d(TAG, "Joined-network monitoring started (gateway MAC readable: ${neighbors.available})")
        } catch (e: Exception) {
            // Missing ACCESS_NETWORK_STATE or too many callbacks: run without this monitor
            Log.e(TAG, "Could not register network callbacks", e)
            stop()
        }
    }

    @Synchronized
    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        listOfNotNull(wifiCallback, vpnCallback).forEach {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (e: Exception) {
                // Was never registered
            }
        }
        wifiCallback = null
        vpnCallback = null
        thread?.quitSafely()
        thread = null
        handler = null
        // Callbacks already in flight are dropped with the looper; state is rebuilt on start()
    }

    /** Data purge: forget remembered networks and the current session. */
    fun clearHistory() {
        store.clear()
        val h = handler
        if (h != null) h.post { analyzer.reset() } else analyzer.reset()
    }

    // ==================== Callbacks (handler thread) ====================

    private fun newWifiCallback(): ConnectivityManager.NetworkCallback {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                stateOf(network).capabilities = capabilities
                evaluate()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                stateOf(network).link = linkProperties
                evaluate()
            }

            override fun onLost(network: Network) {
                links.remove(network.networkHandle)
                if (activeHandle == network.networkHandle) {
                    activeHandle = links.keys.firstOrNull()
                    analyzer.onDisconnected()
                }
            }
        }
        // On Android 12+ the WifiInfo inside NetworkCapabilities has its SSID/BSSID removed
        // unless the callback asks for location-sensitive fields
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    callback.onCapabilitiesChanged(network, capabilities)

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    callback.onLinkPropertiesChanged(network, linkProperties)

                override fun onLost(network: Network) = callback.onLost(network)
            }
        } else callback
    }

    private fun newVpnCallback() = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            vpnNetworks.add(network.networkHandle)
            evaluate()
        }

        override fun onLost(network: Network) {
            vpnNetworks.remove(network.networkHandle)
            evaluate()
        }
    }

    private fun stateOf(network: Network): LinkState {
        val handle = network.networkHandle
        if (activeHandle == null || activeHandle !in links) activeHandle = handle
        return links.getOrPut(handle) { LinkState() }
    }

    /**
     * Re-evaluates on a timer as well: the baseline is taken once link setup has settled,
     * a roam is not signalled below Android 12, and the neighbour table has no callback.
     */
    private val pollRunnable = object : Runnable {
        override fun run() {
            evaluate()
            handler?.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private fun evaluate() {
        val handle = activeHandle ?: return
        val state = links[handle] ?: return
        val capabilities = state.capabilities ?: return
        val link = state.link ?: return
        try {
            val snapshot = buildSnapshot(handle, capabilities, link)
            // Whatever the interception toggle says: the following detection uses this
            store.noteJoinedBssid(snapshot.bssid, snapshot.timestampMs)
            if (!enabled) return
            val key = JoinedNetworkStore.keyFor(snapshot.ssid, snapshot.bssid)
            val known = key?.let(store::get)
            val nameKey = JoinedNetworkStore.nameKeyFor(snapshot.ssid)
            val knownForName = nameKey?.let(store::get)
            val result = analyzer.onSnapshot(
                snapshot, known,
                keyOf = { JoinedNetworkStore.keyFor(it.ssid, it.bssid) },
                knownForName = knownForName
            )
            result.learn?.let(store::put)
            val learnedFrom = result.learnedFrom
            if (learnedFrom != null && nameKey != null) {
                store.put((knownForName ?: NetworkFingerprint(key = nameKey)).mergedNameWide(learnedFrom))
            }
            result.assessment?.let(::report)
        } catch (e: Exception) {
            Log.e(TAG, "Joined-network evaluation failed", e)
        }
    }

    private fun report(a: LinkAssessment) {
        val type = JoinedNetworkReport.anomalyType(a)
        val s = a.snapshot
        rogueWifiMonitor.reportAnomaly(
            type = type,
            description = JoinedNetworkReport.description(a),
            technicalDetails = JoinedNetworkReport.technicalDetails(a, neighbors.available),
            ssid = s.ssid,
            bssid = s.bssid,
            rssi = s.rssi,
            confidence = JoinedNetworkReport.confidence(a.level),
            contributingFactors = JoinedNetworkReport.factors(a),
            // Per network and severity: an escalation is reported at once, a repeat at the
            // same level waits for the cooldown
            cooldownKey = "${s.bssid ?: s.ssid ?: s.networkHandle}|${a.level.name}",
            threatScore = JoinedNetworkAnalyzer.threatScore(a.level, a.score)
        )
        if (a.level.severity >= ThreatLevel.MEDIUM.severity) {
            Log.w(TAG, "Joined network: ${type.displayName}, score ${a.score}, ${a.level}")
        }
    }

    // ==================== Snapshot ====================

    private fun buildSnapshot(handle: Long, capabilities: NetworkCapabilities, link: LinkProperties): LinkSnapshot {
        val wifiInfo = currentWifiInfo(capabilities)
        val ssid = wifiInfo?.ssid?.removeSurrounding("\"")
            ?.takeIf { it.isNotEmpty() && it != UNKNOWN_SSID }
        val bssid = Addr.normalizeMac(wifiInfo?.bssid)?.takeIf { it != REDACTED_BSSID }
        val rssi = wifiInfo?.rssi?.takeIf { it in -126..-1 }

        val gateways = link.routes
            .filter { it.isDefaultRoute }
            .mapNotNull { route -> route.gateway?.takeIf { !it.isAnyLocalAddress }?.hostAddress }
            .mapNotNull(Addr::normalize)
            .distinct()

        val proxy = link.httpProxy?.let { p ->
            val pac = p.pacFileUrl?.toString()?.takeIf { it.isNotEmpty() }
            pac ?: p.host?.takeIf { it.isNotEmpty() }?.let { "$it:${p.port}" }
        }

        return LinkSnapshot(
            timestampMs = System.currentTimeMillis(),
            networkHandle = handle,
            ssid = ssid,
            bssid = bssid,
            security = securityOf(wifiInfo, bssid),
            rssi = rssi,
            linkAddresses = link.linkAddresses.mapNotNull { la ->
                Addr.normalize(la.address.hostAddress)?.let { "$it/${la.prefixLength}" }
            },
            gateways = gateways,
            neighbors = neighbors.read(link.interfaceName),
            dnsServers = link.dnsServers.mapNotNull { Addr.normalize(it.hostAddress) }.distinct(),
            privateDnsActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) link.isPrivateDnsActive else null,
            privateDnsServerName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) link.privateDnsServerName else null,
            validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            partialConnectivity = hasPartialConnectivity(capabilities),
            httpProxy = proxy,
            vpnActive = vpnNetworks.isNotEmpty(),
            evilTwinReportedForSsid = ssid != null && rogueWifiMonitor.anomalies.value.any {
                it.type == RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN && it.ssid == ssid &&
                    WifiDisconnectRules.corroborates(it) &&
                    System.currentTimeMillis() - it.timestamp <= EVIL_TWIN_RELEVANCE_MS
            }
        )
    }

    /**
     * NET_CAPABILITY_PARTIAL_CONNECTIVITY (value 24, Android 10+) is a system API constant;
     * the capability itself is reported to every app. Unknown values are simply "not set".
     */
    @SuppressLint("WrongConstant")
    private fun hasPartialConnectivity(capabilities: NetworkCapabilities): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && capabilities.hasCapability(NET_CAPABILITY_PARTIAL_CONNECTIVITY)

    /** WifiInfo with SSID/BSSID where the platform and permissions allow it. */
    @Suppress("DEPRECATION")
    private fun currentWifiInfo(capabilities: NetworkCapabilities): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fromCallback = capabilities.transportInfo as? WifiInfo
            val readable = fromCallback?.bssid?.let { Addr.normalizeMac(it) != REDACTED_BSSID } == true
            if (fromCallback != null && readable) return fromCallback
        }
        return try {
            wifiManager.connectionInfo?.takeIf { it.networkId != -1 || it.bssid != null }
        } catch (e: Exception) {
            null
        }
    }

    private fun securityOf(wifiInfo: WifiInfo?, bssid: String?): WifiSecurity {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && wifiInfo != null) {
            val fromInfo = WifiSecurity.fromSecurityType(wifiInfo.currentSecurityType)
            if (fromInfo != WifiSecurity.UNKNOWN) return fromInfo
        }
        // Older releases: the capability string of the access point from the last scan
        if (bssid == null || !hasLocationPermission()) return WifiSecurity.UNKNOWN
        return try {
            @Suppress("DEPRECATION")
            val match = wifiManager.scanResults?.firstOrNull { it.BSSID.equals(bssid, ignoreCase = true) }
            if (match != null) WifiSecurity.fromCapabilities(match.capabilities) else WifiSecurity.UNKNOWN
        } catch (e: SecurityException) {
            WifiSecurity.UNKNOWN
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "JoinedNetworkMonitor"
        private const val POLL_INTERVAL_MS = 20_000L
        /** An evil-twin finding supports a joined-network change for this long. */
        private const val EVIL_TWIN_RELEVANCE_MS = 15 * 60_000L
        private const val NET_CAPABILITY_PARTIAL_CONNECTIVITY = 24
        /** Placeholder the platform returns instead of the BSSID without location access. */
        private const val REDACTED_BSSID = "02:00:00:00:00:00"
        /** WifiManager.UNKNOWN_SSID (API 30 constant; the value is the same on older releases). */
        private const val UNKNOWN_SSID = "<unknown ssid>"
    }
}
