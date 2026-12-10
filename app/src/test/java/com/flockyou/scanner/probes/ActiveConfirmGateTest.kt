package com.flockyou.scanner.probes

import com.flockyou.scanner.probes.ActiveConfirmGate.Decision
import com.flockyou.scanner.probes.ActiveConfirmGate.Refusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveConfirmGateTest {

    private val now = System.currentTimeMillis()

    /** Everything the gate needs, switched on and authorized a minute ago. */
    private fun authorized() = ActiveProbeSettings(
        activeProbesEnabled = true,
        digitalProbesEnabled = true,
        authorizationNote = "Authorised audit, site A",
        authorizationTimestamp = now - 60_000
    )

    private fun fenced() = authorized().copy(
        authorizationLatMin = 10.0, authorizationLatMax = 11.0,
        authorizationLonMin = 20.0, authorizationLonMax = 21.0
    )

    private fun evaluate(
        settings: ActiveProbeSettings = authorized(),
        featureEnabled: Boolean = true,
        scanning: Boolean = true,
        latitude: Double? = null,
        longitude: Double? = null,
        daemonCanAction: Boolean? = true
    ) = ActiveConfirmGate.evaluate(featureEnabled, scanning, settings, latitude, longitude, daemonCanAction, now)

    private fun assertRefused(expected: Refusal, decision: Decision) =
        assertEquals(Decision.Refused(expected), decision)

    @Test
    fun `open when every condition holds`() {
        assertEquals(Decision.Open, evaluate())
        assertEquals(Decision.Open, evaluate(fenced(), latitude = 10.5, longitude = 20.5))
    }

    @Test
    fun `default settings are refused`() {
        assertRefused(Refusal.PROBES_OFF, evaluate(ActiveProbeSettings()))
    }

    @Test
    fun `refused when monitor mode is not in the build`() {
        assertRefused(Refusal.FEATURE_NOT_IN_BUILD, evaluate(featureEnabled = false))
    }

    @Test
    fun `refused while scanning is stopped`() {
        assertRefused(Refusal.SCANNING_STOPPED, evaluate(scanning = false))
    }

    @Test
    fun `refused when the master switch is off`() {
        assertRefused(Refusal.PROBES_OFF, evaluate(authorized().copy(activeProbesEnabled = false)))
    }

    @Test
    fun `refused when the probe's category is off, whatever the other categories say`() {
        val others = authorized().copy(
            digitalProbesEnabled = false,
            publicSafetyProbesEnabled = true, infrastructureProbesEnabled = true,
            industrialProbesEnabled = true, physicalAccessProbesEnabled = true
        )
        assertRefused(Refusal.CATEGORY_OFF, evaluate(others))
    }

    @Test
    fun `refused without an authorization note or timestamp`() {
        assertRefused(Refusal.NO_AUTHORIZATION, evaluate(authorized().copy(authorizationNote = "  ")))
        assertRefused(Refusal.NO_AUTHORIZATION, evaluate(authorized().copy(authorizationTimestamp = 0)))
    }

    @Test
    fun `refused when the authorization has expired`() {
        val expired = authorized().copy(
            authorizationTimestamp = now - 25 * 60 * 60 * 1000L,
            authorizationExpirationMs = 24 * 60 * 60 * 1000L
        )
        assertRefused(Refusal.AUTHORIZATION_EXPIRED, evaluate(expired))
        // One millisecond inside the window still counts
        val edge = authorized().copy(authorizationTimestamp = now - 1000, authorizationExpirationMs = 60_000)
        assertEquals(Decision.Open, evaluate(edge))
    }

    @Test
    fun `refused when the authorization is dated in the future`() {
        assertRefused(
            Refusal.AUTHORIZATION_EXPIRED,
            evaluate(authorized().copy(authorizationTimestamp = now + 60 * 60 * 1000L))
        )
    }

    @Test
    fun `refused when a per-probe consent list does not name this probe`() {
        assertRefused(Refusal.NO_PROBE_CONSENT, evaluate(authorized().copy(consentedProbes = setOf("tire_kicker"))))
        assertEquals(
            Decision.Open,
            evaluate(authorized().copy(consentedProbes = setOf("tire_kicker", "wifi_presence_check")))
        )
    }

    @Test
    fun `with a geofence an unknown location is not authorized`() {
        assertRefused(Refusal.LOCATION_UNKNOWN, evaluate(fenced()))
        assertRefused(Refusal.LOCATION_UNKNOWN, evaluate(fenced(), latitude = 10.5))
        assertRefused(Refusal.LOCATION_UNKNOWN, evaluate(fenced(), longitude = 20.5))
        assertRefused(Refusal.LOCATION_UNKNOWN, evaluate(fenced(), latitude = Double.NaN, longitude = 20.5))
    }

    @Test
    fun `refused outside the geofence`() {
        assertRefused(Refusal.OUTSIDE_GEOFENCE, evaluate(fenced(), latitude = 12.0, longitude = 20.5))
        assertRefused(Refusal.OUTSIDE_GEOFENCE, evaluate(fenced(), latitude = 10.5, longitude = 19.9))
    }

    @Test
    fun `without a geofence the location does not matter`() {
        assertEquals(Decision.Open, evaluate(latitude = null, longitude = null))
    }

    @Test
    fun `refused until the daemon says it has the action command`() {
        assertRefused(Refusal.DAEMON_UNKNOWN, evaluate(daemonCanAction = null))
        assertRefused(Refusal.DAEMON_NO_ACTION, evaluate(daemonCanAction = false))
    }

    @Test
    fun `no single switch opens the gate`() {
        // Each condition alone, the others at their defaults
        val base = ActiveProbeSettings()
        val candidates = listOf(
            base.copy(activeProbesEnabled = true),
            base.copy(digitalProbesEnabled = true),
            base.copy(authorizationNote = "x", authorizationTimestamp = now),
            base.copy(activeProbesEnabled = true, digitalProbesEnabled = true),
            base.copy(activeProbesEnabled = true, authorizationNote = "x", authorizationTimestamp = now),
            base.copy(digitalProbesEnabled = true, authorizationNote = "x", authorizationTimestamp = now)
        )
        for (settings in candidates) assertTrue(evaluate(settings) is Decision.Refused)
    }

    @Test
    fun `the probe is in the catalog as an active WiFi probe that needs consent`() {
        val probe = ProbeCatalog.getById("wifi_presence_check")
        assertNotNull(probe)
        assertEquals(ProbeType.ACTIVE, probe!!.type)
        assertEquals(ProbeHardware.WIFI, probe.hardware)
        assertEquals(ProbeCategory.DIGITAL, probe.category)
        assertTrue(probe.requiresConsent)
        val warning = probe.consentWarning.orEmpty().lowercase()
        assertTrue("transmits" in warning && "not yours" in warning && "unlawful" in warning)
        // What the daemon does, and what is not verified; no claim beyond that
        assertTrue("current randomized wifi address" in warning && "not the factory address" in warning)
        assertTrue("anyone listening on the channel can capture it" in warning)
        assertTrue("has not been verified on a device" in warning)
        assertTrue(probe in ProbeCatalog.ACTIVE_PROBES && probe in ProbeCatalog.PROBES_REQUIRING_CONSENT)
        // Ids stay unique
        assertEquals(ProbeCatalog.ALL_PROBES.size, ProbeCatalog.ALL_PROBES.map { it.id }.toSet().size)
    }

    // ---- pacing ----

    @Test
    fun `one frame every five seconds overall and one a minute per device`() {
        val limiter = ActiveConfirmRateLimiter()
        assertEquals(0L, limiter.waitMs("aa", 1_000))
        limiter.record("aa", 1_000)
        assertEquals(60_000L, limiter.waitMs("aa", 1_000))
        assertEquals(5_000L, limiter.waitMs("bb", 1_000))
        assertEquals(1L, limiter.waitMs("bb", 5_999))
        assertEquals(0L, limiter.waitMs("bb", 6_000))
        limiter.record("bb", 6_000)
        // "aa" is still cooling down after the global interval has passed again
        assertEquals(50_000L, limiter.waitMs("aa", 11_000))
        assertEquals(0L, limiter.waitMs("aa", 61_000))
    }

    @Test
    fun `the limits are at least as strict as the daemon's one frame per second`() {
        assertTrue(ActiveConfirmRateLimiter.MIN_INTERVAL_MS >= 1_000)
        assertTrue(ActiveConfirmRateLimiter.PER_TARGET_COOLDOWN_MS >= ActiveConfirmRateLimiter.MIN_INTERVAL_MS)
    }

    @Test
    fun `a clock that jumps back does not open the limiter`() {
        val limiter = ActiveConfirmRateLimiter()
        limiter.record("aa", 100_000)
        assertTrue(limiter.waitMs("bb", 50_000) >= ActiveConfirmRateLimiter.MIN_INTERVAL_MS)
        assertTrue(limiter.waitMs("aa", 50_000) > 0)
    }

    // ---- status freshness (banner in the UI process) ----

    @Test
    fun `an old report from the service does not count as open`() {
        val status = ActiveConfirmStatus(gateOpen = true, couldOpen = true, reportedAtMs = 1_000_000)
        assertTrue(status.isOpenNow(1_000_000 + 10_000))
        assertTrue(!status.isOpenNow(1_000_000 + ActiveConfirmStatus.STALE_AFTER_MS + 1))
        assertTrue(!status.couldOpenNow(1_000_000 + ActiveConfirmStatus.STALE_AFTER_MS + 1))
        assertTrue(!ActiveConfirmStatus().isOpenNow(1_000_000))
    }

    // ---- stored pacing ----

    @Test
    fun `restored limits hold and never loosen what is already known`() {
        val limiter = ActiveConfirmRateLimiter()
        limiter.record("aa", 100_000)
        // An older stored state does not move the marks back
        limiter.restore(ActiveConfirmPacing(lastSentAtMs = 50_000, targets = listOf("aa" to 50_000, "bb" to 90_000)))
        assertEquals(60_000L, limiter.waitMs("aa", 100_000))
        assertEquals(50_000L, limiter.waitMs("bb", 100_000))
        assertEquals(5_000L, limiter.waitMs("cc", 100_000))
        // A newer one does
        limiter.restore(ActiveConfirmPacing(lastSentAtMs = 200_000, targets = listOf("aa" to 200_000)))
        assertEquals(60_000L, limiter.waitMs("aa", 200_000))
    }

    @Test
    fun `stored marks dated after the current time keep the limiter shut`() {
        val limiter = ActiveConfirmRateLimiter()
        limiter.restore(ActiveConfirmPacing(lastSentAtMs = 1_000_000, targets = listOf("aa" to 1_000_000)))
        assertTrue(limiter.waitMs("aa", 10) > ActiveConfirmRateLimiter.PER_TARGET_COOLDOWN_MS)
        assertTrue(limiter.waitMs("bb", 10) >= ActiveConfirmRateLimiter.MIN_INTERVAL_MS)
        assertEquals(0L, limiter.waitMs("bb", 1_005_000))
    }

    @Test
    fun `the snapshot is bounded and drops finished cooldowns`() {
        val limiter = ActiveConfirmRateLimiter()
        for (i in 0 until 40) limiter.record("%02x".format(i), 1_000_000L + i * 5_000L)
        val snapshot = limiter.snapshot()
        assertTrue(snapshot.targets.size <= ActiveConfirmRateLimiter.MAX_TARGETS)
        assertEquals(1_000_000L + 39 * 5_000L, snapshot.lastSentAtMs)
        // Only devices still inside their minute
        assertTrue(snapshot.targets.all { snapshot.lastSentAtMs!! - it.second < ActiveConfirmRateLimiter.PER_TARGET_COOLDOWN_MS })
    }

    @Test
    fun `stored targets round trip and garbage is skipped`() {
        val key = ActiveConfirmRateLimiter.targetKey("AA:BB:CC:00:00:01")
        assertEquals(key, ActiveConfirmRateLimiter.targetKey(" aa:bb:cc:00:00:01 "))
        assertEquals(16, key.length)
        val targets = listOf(key to 123L, "00ff" to 456L)
        assertEquals(targets, decodeTargets(encodeTargets(targets)))
        assertEquals(listOf("ab" to 5L), decodeTargets("ab=5;;zz=1;cd;ef=x;=7"))
        assertEquals(emptyList<Pair<String, Long>>(), decodeTargets(null))
        // An address is never written, even if handed in by mistake
        assertEquals("", encodeTargets(listOf("aa:bb:cc:00:00:01" to 1L)))
    }
}
