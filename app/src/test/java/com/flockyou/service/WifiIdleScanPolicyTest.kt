package com.flockyou.service

import com.flockyou.service.WifiIdleScanPolicy.Action
import com.flockyou.service.WifiIdleScanPolicy.FailureKind
import com.flockyou.service.WifiIdleScanPolicy.Transition
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device-idle (deep doze) handling of WiFi scans. Shape of the evidence: scans every 10 s with
 * the screen off, then every WifiManager.startScan() refused from the moment the device goes
 * idle, logged as "Error -3 ... Next attempt in 80s" with a growing backoff.
 */
class WifiIdleScanPolicyTest {

    private val t0 = 1_000_000L

    @After
    fun tearDown() = WifiIdleStallGuard.reset()

    // ---- privileged path selection ----

    private fun caps(
        privileged: Boolean = true,
        networkSettings: Boolean = false,
        locationHardware: Boolean = false,
        reachable: Boolean = true
    ) = WifiIdleScanCapabilities(privileged, networkSettings, locationHardware, reachable)

    @Test
    fun `sideload never gets the WifiScanner path`() {
        assertEquals(
            WifiIdleScanPath.NONE,
            WifiIdleScanPathSelector.select(caps(privileged = false, networkSettings = true, locationHardware = true))
        )
    }

    @Test
    fun `platform-signed OEM with NETWORK_SETTINGS gets the WifiScanner path`() {
        assertEquals(WifiIdleScanPath.WIFI_SCANNER, WifiIdleScanPathSelector.select(caps(networkSettings = true)))
    }

    @Test
    fun `LOCATION_HARDWARE alone is enough for the WifiScanner path`() {
        assertEquals(WifiIdleScanPath.WIFI_SCANNER, WifiIdleScanPathSelector.select(caps(locationHardware = true)))
    }

    @Test
    fun `privileged install with neither permission is paused like sideload`() {
        assertEquals(WifiIdleScanPath.NONE, WifiIdleScanPathSelector.select(caps()))
    }

    @Test
    fun `WifiScanner blocked as hidden API means no privileged path`() {
        assertEquals(
            WifiIdleScanPath.NONE,
            WifiIdleScanPathSelector.select(caps(networkSettings = true, reachable = false))
        )
    }

    // ---- idle state -> action ----

    @Test
    fun `awake device scans normally on every path`() {
        assertEquals(Action.SCAN_NORMAL, WifiIdleScanPolicy(WifiIdleScanPath.NONE).action())
        assertEquals(Action.SCAN_NORMAL, WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER).action())
    }

    @Test
    fun `idle without a privileged path pauses and resumes when idle ends`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.NONE)
        assertEquals(Transition.ENTERED_IDLE, policy.onIdleState(true, t0))
        assertEquals(Action.PAUSED, policy.action())
        assertEquals(t0, policy.idleSinceMs)
        assertFalse(policy.privilegedPathInUse)
        // Repeated readings of the same state are not transitions
        assertEquals(Transition.NONE, policy.onIdleState(true, t0 + 5_000L))
        assertEquals(t0, policy.idleSinceMs)

        assertEquals(Transition.EXITED_IDLE, policy.onIdleState(false, t0 + 600_000L))
        assertEquals(Action.SCAN_NORMAL, policy.action())
        assertNull(policy.idleSinceMs)
        val last = policy.lastIdlePeriod!!
        assertEquals(600_000L, last.durationMs)
        assertTrue(last.paused)
    }

    @Test
    fun `idle with the WifiScanner path keeps scanning`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, t0)
        assertEquals(Action.SCAN_PRIVILEGED, policy.action())
        assertTrue(policy.privilegedPathInUse)
        policy.onIdleState(false, t0 + 60_000L)
        assertFalse(policy.lastIdlePeriod!!.paused)
    }

    @Test
    fun `privileged idle interval is never faster than the floor and never faster than configured`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        assertEquals(WifiIdleScanPolicy.IDLE_MIN_INTERVAL_MS, policy.idleIntervalMs(10_000L))
        assertEquals(60_000L, policy.idleIntervalMs(60_000L))
    }

    @Test
    fun `privileged path is dropped after repeated failures and retried in the next idle period`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, t0)
        assertFalse(policy.onPrivilegedFailure())
        assertEquals(Action.SCAN_PRIVILEGED, policy.action())
        assertTrue(policy.onPrivilegedFailure())
        assertEquals(Action.PAUSED, policy.action())
        assertFalse(policy.privilegedPathInUse)
        // Already dropped: further reports change nothing
        assertFalse(policy.onPrivilegedFailure())

        policy.onIdleState(false, t0 + 100_000L)
        assertTrue(policy.lastIdlePeriod!!.paused)
        policy.onIdleState(true, t0 + 200_000L)
        assertEquals(Action.SCAN_PRIVILEGED, policy.action())
    }

    @Test
    fun `a success between failures keeps the privileged path`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, t0)
        assertFalse(policy.onPrivilegedFailure())
        policy.onScanSuccess()
        assertFalse(policy.onPrivilegedFailure())
        assertEquals(Action.SCAN_PRIVILEGED, policy.action())
    }

    // ---- failures are not scan errors while idle ----

    @Test
    fun `a request refused while the device is idle is not a scan error`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.NONE)
        // The refusal can arrive before this process has seen the idle transition
        assertEquals(FailureKind.IDLE_REFUSAL, policy.classifyFailure(deviceIdleNow = true, now = t0))
        policy.onIdleState(true, t0)
        assertEquals(FailureKind.IDLE_REFUSAL, policy.classifyFailure(deviceIdleNow = true, now = t0 + 1_000L))
        // ... or after the device has already left idle but before the next tick noticed
        assertEquals(FailureKind.IDLE_REFUSAL, policy.classifyFailure(deviceIdleNow = false, now = t0 + 2_000L))
    }

    @Test
    fun `a request refused just after idle ended is the exit race, later ones are real`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.NONE)
        policy.onIdleState(true, t0)
        policy.onIdleState(false, t0 + 60_000L)
        assertEquals(FailureKind.IDLE_EXIT_RACE, policy.classifyFailure(false, t0 + 60_100L))
        assertEquals(
            FailureKind.REAL,
            policy.classifyFailure(false, t0 + 60_000L + WifiIdleScanPolicy.IDLE_EXIT_GRACE_MS)
        )
    }

    @Test
    fun `a failure on a device that was never idle is a real failure`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.NONE)
        assertEquals(FailureKind.REAL, policy.classifyFailure(deviceIdleNow = false, now = t0))
    }

    // ---- pacing around idle ----

    @Test
    fun `a request refused in idle does not cost backoff or a throttle slot`() {
        val pacer = WifiScanPacer()
        repeat(3) { i -> pacer.recordRequest(t0 + i * 30_000L) }
        // Fourth request of the window is refused because the device went idle
        pacer.recordRequest(t0 + 90_000L)
        pacer.forgetLastRequest()
        assertEquals(0, pacer.failureCount)
        // Idle ends 5 s later: the slot is still free, so the scan goes out at once
        assertEquals(0L, pacer.waitMs(t0 + 95_000L, 30_000L, throttled = true))
    }

    @Test
    fun `scan goes out immediately when idle ends`() {
        val pacer = WifiScanPacer()
        pacer.recordRequest(t0)
        assertTrue(pacer.waitMs(t0 + 1_000L, 10_000L, throttled = false) > 0L)
        pacer.allowImmediateRequest()
        assertEquals(0L, pacer.waitMs(t0 + 1_000L, 10_000L, throttled = false))
    }

    @Test
    fun `immediate request after idle still respects the system throttle window`() {
        val pacer = WifiScanPacer()
        repeat(4) { i -> pacer.recordRequest(t0 + i * 1_000L) }
        pacer.allowImmediateRequest()
        assertTrue(pacer.waitMs(t0 + 10_000L, 30_000L, throttled = true) > 0L)
    }

    // ---- watchdog ----

    @Test
    fun `watchdog does not treat WiFi detectors as stalled while idle or just after`() {
        val wifi = DetectorHealthStatus.DETECTOR_WIFI
        val rogue = DetectorHealthStatus.DETECTOR_ROGUE_WIFI
        assertFalse(WifiIdleStallGuard.excusesStall(wifi, t0))

        WifiIdleStallGuard.onIdleEntered()
        assertTrue(WifiIdleStallGuard.excusesStall(wifi, t0 + 3_600_000L))
        assertTrue(WifiIdleStallGuard.excusesStall(rogue, t0 + 3_600_000L))
        // Other detectors are unaffected
        assertFalse(WifiIdleStallGuard.excusesStall(DetectorHealthStatus.DETECTOR_ULTRASONIC, t0))

        WifiIdleStallGuard.onIdleExited(t0)
        assertTrue(WifiIdleStallGuard.excusesStall(wifi, t0 + 5_000L))
        // A WiFi detector that stays silent after idle ended is a stall again
        assertFalse(WifiIdleStallGuard.excusesStall(wifi, t0 + WifiIdleStallGuard.RESUME_GRACE_MS))
    }

    // ---- status ----

    @Test
    fun `paused status survives the IPC string round trip`() {
        val status = SubsystemStatus.Paused(WifiScanController.IDLE_PAUSE_REASON)
        assertEquals("Paused:device idle", status.toIpcString())
        assertEquals(status, SubsystemStatus.fromIpcString(status.toIpcString()))
    }

    @Test
    fun `idle notice says paused by the system with the time since the last scan`() {
        val notice = WifiIdleStatusText.notice(
            idleSinceMs = t0, privilegedScan = false,
            lastIdleEndMs = null, lastIdleDurationMs = 0L, lastIdlePaused = false,
            lastSuccessMs = t0 - 5_000L, nowMs = t0 + 175_000L
        )!!
        assertEquals(WifiIdleStatusText.NoticeKind.PAUSED, notice.kind)
        assertEquals("WiFi scanning paused by the system while the device is idle", notice.title)
        assertEquals("Last successful scan 3 min ago", notice.detail)
    }

    @Test
    fun `idle notice on the privileged path says scanning continues`() {
        val notice = WifiIdleStatusText.notice(
            idleSinceMs = t0, privilegedScan = true,
            lastIdleEndMs = null, lastIdleDurationMs = 0L, lastIdlePaused = false,
            lastSuccessMs = t0 + 20_000L, nowMs = t0 + 32_000L
        )!!
        assertEquals(WifiIdleStatusText.NoticeKind.SCANNING_PRIVILEGED, notice.kind)
        assertEquals("Last successful scan 12s ago", notice.detail)
    }

    @Test
    fun `after idle the notice reports how long scanning was paused`() {
        val notice = WifiIdleStatusText.notice(
            idleSinceMs = null, privilegedScan = false,
            lastIdleEndMs = t0, lastIdleDurationMs = 42 * 60_000L, lastIdlePaused = true,
            lastSuccessMs = t0 + 2_000L, nowMs = t0 + 10_000L
        )!!
        assertEquals(WifiIdleStatusText.NoticeKind.RESUMED, notice.kind)
        assertEquals(
            "WiFi scanning was paused by the system for 42 min while the device was idle",
            notice.title
        )
        assertEquals("Resumed 10s ago. Last successful scan 8s ago", notice.detail)
    }

    @Test
    fun `no notice when idle never paused scanning`() {
        assertNull(
            WifiIdleStatusText.notice(null, false, null, 0L, false, t0, t0 + 1_000L)
        )
        // Last idle period was covered by the privileged path
        assertNull(
            WifiIdleStatusText.notice(null, false, t0, 60_000L, false, t0, t0 + 1_000L)
        )
    }

    @Test
    fun `elapsed labels and no-scan-yet wording`() {
        assertEquals("No successful scan yet", WifiIdleStatusText.lastScanLabel(null, t0))
        assertEquals("0s", WifiIdleStatusText.elapsedLabel(-5L))
        assertEquals("59s", WifiIdleStatusText.elapsedLabel(59_999L))
        assertEquals("1 min", WifiIdleStatusText.elapsedLabel(60_000L))
        assertEquals("2 h 5 min", WifiIdleStatusText.elapsedLabel(125 * 60_000L))
    }

    @Test
    fun `the WifiScanner request uses the only scan type allowed without NETWORK_STACK`() {
        // Any other type is answered with REASON_INVALID_REQUEST (-3) by the WiFi scanning service
        assertEquals(
            "SCAN_TYPE_LOW_LATENCY",
            com.flockyou.scanner.system.WifiScannerIdleBridge.SCAN_TYPE_CONSTANT
        )
    }

    @Test
    fun `an unanswered WifiScanner request is given time before it counts as failed`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, 1_000L)
        // Device measurement: results about 6.4 s after the request
        val (early, remaining) = policy.pendingPrivilegedVerdict(requestedAt = 10_000L, now = 16_400L)
        assertEquals(WifiIdleScanPolicy.PendingVerdict.WAIT, early)
        assertEquals(WifiIdleScanPolicy.PRIVILEGED_RESULT_TIMEOUT_MS - 6_400L, remaining)
        val (late, _) = policy.pendingPrivilegedVerdict(
            requestedAt = 10_000L, now = 10_000L + WifiIdleScanPolicy.PRIVILEGED_RESULT_TIMEOUT_MS
        )
        assertEquals(WifiIdleScanPolicy.PendingVerdict.FAILED, late)
    }

    @Test
    fun `an unanswered WifiScanner request is not a failure when idle has ended`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, 1_000L)
        policy.onIdleState(false, 12_000L)
        val (verdict, _) = policy.pendingPrivilegedVerdict(requestedAt = 10_000L, now = 12_460L)
        assertEquals(WifiIdleScanPolicy.PendingVerdict.ABANDON, verdict)
    }

    @Test
    fun `a dropped privileged path is tried again within the same idle period`() {
        val policy = WifiIdleScanPolicy(WifiIdleScanPath.WIFI_SCANNER)
        policy.onIdleState(true, 0L)
        repeat(WifiIdleScanPolicy.MAX_PRIVILEGED_FAILURES) { policy.onPrivilegedFailure(now = 1_000L) }
        assertEquals(WifiIdleScanPolicy.Action.PAUSED, policy.action(now = 2_000L))
        assertEquals(
            WifiIdleScanPolicy.Action.PAUSED,
            policy.action(now = 1_000L + WifiIdleScanPolicy.PRIVILEGED_RETRY_AFTER_MS - 1)
        )
        assertEquals(
            WifiIdleScanPolicy.Action.SCAN_PRIVILEGED,
            policy.action(now = 1_000L + WifiIdleScanPolicy.PRIVILEGED_RETRY_AFTER_MS)
        )
    }
}
