package com.flockyou.scanner.probes

import org.junit.Assert.*
import org.junit.Test

class ActiveProbeAuthorizationTest {
    private val now = 1_700_000_000_000L
    private val probe = ProbeCatalog.getById("tire_kicker")!!

    private fun settings() = ActiveProbeSettings(
        activeProbesEnabled = true,
        publicSafetyProbesEnabled = true,
        digitalProbesEnabled = true,
        authorizationNote = "Authorized field audit",
        authorizationTimestamp = now - 60_000,
        authorizationTokenHash = ""
    )

    private val repository = ActiveProbeSettingsRepository::class.java

    @Test
    fun `positive common decision and valid integrity`() {
        val base = settings()
        assertTrue(evaluate(base).allowed)
        val hashed = base.copy(
            authorizationTokenHash = ActiveProbeAuthorization.integrityHash(base.authorizationNote, base.authorizationTimestamp)
        )
        assertTrue(evaluate(hashed).allowed)
    }

    @Test
    fun `master category note and future clock fail`() {
        assertEquals(ActiveProbeAuthorization.Denial.PROBES_OFF, evaluate(settings().copy(activeProbesEnabled = false)).denial)
        assertEquals(ActiveProbeAuthorization.Denial.CATEGORY_OFF, evaluate(settings().copy(publicSafetyProbesEnabled = false)).denial)
        assertEquals(ActiveProbeAuthorization.Denial.NO_AUTHORIZATION, evaluate(settings().copy(authorizationNote = " ")).denial)
        assertEquals(ActiveProbeAuthorization.Denial.EXPIRED, evaluate(settings().copy(authorizationTimestamp = now + 300_001)).denial)
        assertEquals(ActiveProbeAuthorization.Denial.EXPIRED, evaluate(settings().copy(authorizationTimestamp = now - 86_400_001)).denial)
    }

    @Test
    fun `integrity mismatch is not hidden by expiry and malformed hash is not repaired by pure check`() {
        val mismatch = settings().copy(authorizationTokenHash = "0".repeat(64), authorizationTimestamp = now - 100_000_000)
        assertEquals(ActiveProbeAuthorization.Denial.INTEGRITY, evaluate(mismatch).denial)
        val mismatchCurrent = mismatch.copy(authorizationTimestamp = now - 1)
        assertEquals(ActiveProbeAuthorization.Denial.INTEGRITY, evaluate(mismatchCurrent).denial)
        assertFalse(ActiveProbeAuthorization.integrityMatches(settings().copy(authorizationTokenHash = "A".repeat(64))))
        assertFalse(ActiveProbeAuthorization.integrityMatches(settings().copy(authorizationHashBackfilled = true)))
    }

    @Test
    fun `legacy backfill is once and malformed hash is never repaired by eligibility`() {
        val legacy = settings()
        val backfill = ActiveProbeAuthorization.legacyBackfillHash(legacy)!!
        assertEquals(64, backfill.length)
        assertTrue(backfill.matches(Regex("[0-9a-f]{64}")))
        assertEquals(backfill, ActiveProbeAuthorization.integrityHash(legacy.authorizationNote, legacy.authorizationTimestamp))
        assertNull(ActiveProbeAuthorization.legacyBackfillHash(legacy.copy(authorizationHashBackfilled = true)))
        assertNull(ActiveProbeAuthorization.legacyBackfillHash(legacy.copy(authorizationTokenHash = backfill)))
        assertNull(ActiveProbeAuthorization.legacyBackfillHash(legacy.copy(authorizationTokenHash = "A".repeat(64))))
        assertNull(ActiveProbeAuthorization.legacyBackfillHash(legacy.copy(authorizationNote = "")))
        assertNull(ActiveProbeAuthorization.legacyBackfillHash(legacy.copy(authorizationTimestamp = 0)))
    }

    @Test
    fun `consent legacy empty explicit empty membership and revoke state`() {
        assertTrue(evaluate(settings().copy(probeConsentConfigured = false, consentedProbes = emptySet())).allowed)
        assertEquals(
            ActiveProbeAuthorization.Denial.NO_PROBE_CONSENT,
            evaluate(settings().copy(probeConsentConfigured = true, consentedProbes = emptySet())).denial
        )
        assertTrue(evaluate(settings().copy(probeConsentConfigured = true, consentedProbes = setOf(probe.id))).allowed)
        assertEquals(
            ActiveProbeAuthorization.Denial.NO_PROBE_CONSENT,
            evaluate(settings().copy(probeConsentConfigured = true, consentedProbes = setOf("other"))).denial
        )
    }

    @Test
    fun `both gates give identical answers for consent and integrity`() {
        val repository = mockRepository()
        for (changed in listOf(
            settings().copy(probeConsentConfigured = true),
            settings().copy(authorizationTokenHash = "f".repeat(64))
        )) {
            val permission = repository.isProbeAllowed(changed, probe.id, nowMs = now)
            val gate = ActiveConfirmGate.evaluate(true, true, changed, null, null, true, now)
            if (probe.id == "tire_kicker") {
                assertTrue(permission is ProbeAllowedResult.Denied)
                if (changed.probeConsentConfigured) {
                    assertEquals(ActiveConfirmGate.Refusal.NO_PROBE_CONSENT, (gate as ActiveConfirmGate.Decision.Refused).reason)
                } else {
                    assertEquals(ActiveConfirmGate.Refusal.AUTHORIZATION_INTEGRITY, (gate as ActiveConfirmGate.Decision.Refused).reason)
                }
            }
        }
    }

    @Test
    fun `partial nonfinite invalid and equal meridian fences fail closed`() {
        val partial = settings().copy(authorizationLatMin = 1.0)
        assertEquals(ActiveProbeAuthorization.Denial.INVALID_FENCE, evaluate(partial, 1.0, 1.0).denial)
        val invalid = fenced(-1.0, 1.0, Double.NaN, 1.0)
        assertEquals(ActiveProbeAuthorization.Denial.INVALID_FENCE, evaluate(invalid, 0.0, 0.0).denial)
        val meridian = fenced(-1.0, 1.0, 5.0, 5.0)
        assertTrue(evaluate(meridian, 0.0, 5.0).allowed)
        assertEquals(ActiveProbeAuthorization.Denial.OUTSIDE_GEOFENCE, evaluate(meridian, 0.0, 5.1).denial)
    }

    @Test
    fun `null stale and invalid fixes fail closed and inclusive edges pass`() {
        val fence = fenced(10.0, 20.0, 30.0, 40.0)
        assertEquals(ActiveProbeAuthorization.Denial.LOCATION_UNKNOWN, evaluate(fence).denial)
        assertEquals(
            ActiveProbeAuthorization.Denial.LOCATION_UNKNOWN,
            evaluate(fence, 15.0, 35.0, locationTimestamp = now - 120_001).denial
        )
        assertEquals(ActiveProbeAuthorization.Denial.LOCATION_UNKNOWN, evaluate(fence, 91.0, 35.0).denial)
        assertTrue(evaluate(fence, 10.0, 30.0, locationTimestamp = now).allowed)
        assertTrue(evaluate(fence, 20.0, 40.0, locationTimestamp = now).allowed)
    }

    @Test
    fun `antimeridian matches both edges but not the middle`() {
        val fence = fenced(-10.0, 10.0, 170.0, -170.0)
        for (longitude in listOf(170.0, 179.0, -180.0, -170.0)) {
            assertTrue("longitude $longitude", evaluate(fence, 0.0, longitude).allowed)
        }
        for (longitude in listOf(169.9, 0.0, -169.9)) {
            assertEquals(ActiveProbeAuthorization.Denial.OUTSIDE_GEOFENCE, evaluate(fence, 0.0, longitude).denial)
        }
    }

    @Test
    fun `normalization sorts latitude preserves directed longitude and converts 180`() {
        val fence = ActiveProbeSettingsRepository.GeofenceBounds(20.0, -20.0, 180.0, -170.0).normalized()
        assertEquals(-20.0, fence.latMin, 0.0)
        assertEquals(20.0, fence.latMax, 0.0)
        assertEquals(-180.0, fence.lonMin, 0.0)
        assertEquals(-170.0, fence.lonMax, 0.0)
        assertTrue(fence.lonMin < fence.lonMax)
    }

    private fun fenced(latMin: Double, latMax: Double, lonMin: Double, lonMax: Double) = settings().copy(
        authorizationLatMin = latMin, authorizationLatMax = latMax,
        authorizationLonMin = lonMin, authorizationLonMax = lonMax
    )

    private fun evaluate(
        settings: ActiveProbeSettings,
        latitude: Double? = null,
        longitude: Double? = null,
        locationTimestamp: Long? = null
    ) = ActiveProbeAuthorization.evaluate(settings, probe, latitude, longitude, now, locationTimestamp)

    /** Context-free gate call; every test here exercises only pure settings. */
    private fun mockRepository(): ActiveProbeSettingsRepository =
        ActiveProbeSettingsRepository(org.mockito.Mockito.mock(android.content.Context::class.java))
}
