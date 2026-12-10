package com.flockyou.integrity

import android.provider.Settings
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.screens.partitionFindings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicCameraClassifierTest {

    private fun use(
        sensor: SensorKind = SensorKind.MICROPHONE,
        locked: Boolean = false,
        screenOn: Boolean = true,
        inCall: Boolean = false,
        pkg: String? = null,
        system: Boolean = false,
        own: Boolean = false
    ) = SensorUse(
        sensor = sensor, deviceLocked = locked, screenOn = screenOn, inCall = inCall,
        packageName = pkg, appLabel = pkg?.let { "App" }, isSystemApp = system, isOwnApp = own
    )

    private fun classify(u: SensorUse) = MicCameraClassifier.classifyAt(u, 1_000L)

    @Test
    fun `own use is never an event`() {
        assertNull(classify(use(own = true, locked = true, pkg = "com.flockyou")))
    }

    @Test
    fun `unattributed use while unlocked is informational`() {
        val event = classify(use())!!
        assertEquals(ThreatLevel.INFO, event.severity)
        assertEquals(IntegrityEventKind.MICROPHONE, event.kind)
    }

    @Test
    fun `unattributed use while locked is medium and says attribution is unavailable`() {
        val event = classify(use(sensor = SensorKind.CAMERA, locked = true))!!
        assertEquals(ThreatLevel.MEDIUM, event.severity)
        assertEquals(IntegrityEventKind.CAMERA, event.kind)
        assertTrue(event.detail.contains("cannot see which app"))
    }

    @Test
    fun `screen off counts as unattended even without a keyguard`() {
        assertEquals(ThreatLevel.MEDIUM, classify(use(screenOn = false))!!.severity)
    }

    @Test
    fun `microphone during a call is informational even when locked`() {
        assertEquals(ThreatLevel.INFO, classify(use(locked = true, inCall = true))!!.severity)
        assertEquals(ThreatLevel.INFO, classify(use(locked = true, inCall = true, pkg = "com.voip"))!!.severity)
    }

    @Test
    fun `a call does not excuse the camera`() {
        assertEquals(ThreatLevel.MEDIUM, classify(use(sensor = SensorKind.CAMERA, locked = true, inCall = true))!!.severity)
    }

    @Test
    fun `attributed third-party app while locked is high and named`() {
        val event = classify(use(locked = true, pkg = "com.example.rec"))!!
        assertEquals(ThreatLevel.HIGH, event.severity)
        assertEquals("com.example.rec", event.packageName)
        assertTrue(event.title.startsWith("App used the microphone"))
    }

    @Test
    fun `attributed third-party app while unlocked is informational`() {
        assertEquals(ThreatLevel.INFO, classify(use(pkg = "com.example.rec"))!!.severity)
    }

    @Test
    fun `system app is informational even while locked`() {
        assertEquals(ThreatLevel.INFO, classify(use(locked = true, pkg = "com.android.systemui", system = true))!!.severity)
    }

    @Test
    fun `dedupe key separates apps and sensors`() {
        val a = classify(use(locked = true, pkg = "a"))!!
        val b = classify(use(locked = true, pkg = "b"))!!
        val camera = classify(use(sensor = SensorKind.CAMERA, locked = true, pkg = "a"))!!
        assertFalse(a.dedupeKey == b.dedupeKey)
        assertFalse(a.dedupeKey == camera.dedupeKey)
        assertEquals(a.dedupeKey, classify(use(locked = true, pkg = "a"))!!.dedupeKey)
    }

    @Test
    fun `own ultrasonic recording is excluded from active recordings`() {
        assertTrue(MicCameraClassifier.foreignSessions(listOf(41), setOf(41)).isEmpty())
        assertEquals(setOf(77), MicCameraClassifier.foreignSessions(listOf(41, 77), setOf(41)))
        assertEquals(setOf(77), MicCameraClassifier.foreignSessions(listOf(77), emptySet()))
        assertTrue(MicCameraClassifier.foreignSessions(emptyList(), setOf(41)).isEmpty())
    }

    @Test
    fun `own session ids stay remembered and the history is bounded`() {
        OwnAudioSessions.add(900_001)
        assertTrue(900_001 in OwnAudioSessions.snapshot())
        for (i in 1..40) OwnAudioSessions.add(910_000 + i)
        val snapshot = OwnAudioSessions.snapshot()
        assertFalse(900_001 in snapshot)
        assertTrue(910_040 in snapshot)
        assertTrue(snapshot.size <= 32)
    }
}

class IntegrityEventCodecTest {

    private fun event(ts: Long, key: String = "k", title: String = "Title") = IntegrityEvent(
        timestampMs = ts, kind = IntegrityEventKind.USB, severity = ThreatLevel.HIGH,
        title = title, detail = "Detail", packageName = null, dedupeKey = key
    )

    @Test
    fun `round trip keeps every field`() {
        val events = listOf(
            IntegrityEvent(5, IntegrityEventKind.CAMERA, ThreatLevel.MEDIUM, "T", "D", "com.pkg", "CAMERA:com.pkg:MEDIUM"),
            event(4)
        )
        assertEquals(events, IntegrityEventCodec.decode(IntegrityEventCodec.encode(events)))
    }

    @Test
    fun `separators inside text cannot break the format`() {
        val nasty = event(1, title = "line1\nline2\u001Fmore")
        val decoded = IntegrityEventCodec.decode(IntegrityEventCodec.encode(listOf(nasty, event(2))))
        assertEquals(2, decoded.size)
        assertEquals("line1 line2 more", decoded[0].title)
    }

    @Test
    fun `malformed input is skipped not thrown`() {
        assertTrue(IntegrityEventCodec.decode(null).isEmpty())
        assertTrue(IntegrityEventCodec.decode("").isEmpty())
        assertTrue(IntegrityEventCodec.decode("garbage").isEmpty())
        val good = IntegrityEventCodec.encode(listOf(event(1)))
        val bad = "x\u001FUSB\u001FHIGH\u001Ft\u001Fd\u001F\u001Fk" + "\n" +
            "1\u001FNOPE\u001FHIGH\u001Ft\u001Fd\u001F\u001Fk"
        assertEquals(1, IntegrityEventCodec.decode(good + "\n" + bad).size)
    }

    @Test
    fun `duplicate inside the window is rejected, outside it is accepted`() {
        val existing = listOf(event(1_000))
        assertNull(IntegrityEventCodec.append(existing, event(1_500), dedupeWindowMs = 60_000))
        assertNotNull(IntegrityEventCodec.append(existing, event(61_000), dedupeWindowMs = 60_000))
        assertNotNull(IntegrityEventCodec.append(existing, event(1_500, key = "other"), dedupeWindowMs = 60_000))
    }

    @Test
    fun `log is newest first and capped`() {
        var log = emptyList<IntegrityEvent>()
        for (i in 1..(IntegrityEventCodec.MAX_EVENTS + 10)) {
            log = IntegrityEventCodec.append(log, event(i.toLong(), key = "k$i"), dedupeWindowMs = 0)!!
        }
        assertEquals(IntegrityEventCodec.MAX_EVENTS, log.size)
        assertEquals((IntegrityEventCodec.MAX_EVENTS + 10).toLong(), log.first().timestampMs)
    }
}

class IntegrityModelsTest {

    private fun finding(id: String, severity: ThreatLevel, title: String = id) = IntegrityFinding(
        id = id, category = IntegrityCategory.USB, severity = severity, title = title, explanation = "", advice = ""
    )

    @Test
    fun `settings targets are the documented platform actions`() {
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, SettingsTarget.APP_DETAILS.action)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, SettingsTarget.ACCESSIBILITY.action)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, SettingsTarget.NOTIFICATION_LISTENERS.action)
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, SettingsTarget.USAGE_ACCESS.action)
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, SettingsTarget.OVERLAY.action)
        assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, SettingsTarget.DEFAULT_APPS.action)
        assertEquals(Settings.ACTION_SECURITY_SETTINGS, SettingsTarget.SECURITY.action)
        assertEquals(Settings.ACTION_PRIVACY_SETTINGS, SettingsTarget.PRIVACY.action)
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, SettingsTarget.DEVELOPER_OPTIONS.action)
        assertEquals(Settings.ACTION_NETWORK_OPERATOR_SETTINGS, SettingsTarget.MOBILE_NETWORK.action)
        assertEquals(Settings.ACTION_SETTINGS, SettingsTarget.SETTINGS_HOME.action)
    }

    @Test
    fun `sorting uses severity, not enum order`() {
        val sorted = listOf(
            finding("info", ThreatLevel.INFO),
            finding("critical", ThreatLevel.CRITICAL),
            finding("medium", ThreatLevel.MEDIUM),
            finding("high-b", ThreatLevel.HIGH, "b"),
            finding("high-a", ThreatLevel.HIGH, "a")
        ).sortedBySeverity().map { it.id }
        assertEquals(listOf("critical", "high-a", "high-b", "medium", "info"), sorted)
    }

    @Test
    fun `worst severity`() {
        assertNull(emptyList<IntegrityFinding>().worstSeverity())
        assertEquals(
            ThreatLevel.HIGH,
            listOf(finding("a", ThreatLevel.LOW), finding("b", ThreatLevel.HIGH), finding("c", ThreatLevel.INFO)).worstSeverity()
        )
    }

    @Test
    fun `dismissed findings are separated and both lists stay sorted`() {
        val all = listOf(
            finding("a", ThreatLevel.LOW), finding("b", ThreatLevel.CRITICAL),
            finding("c", ThreatLevel.HIGH), finding("d", ThreatLevel.MEDIUM)
        )
        val (active, dismissed) = partitionFindings(all, setOf("b", "a", "gone"))
        assertEquals(listOf("c", "d"), active.map { it.id })
        assertEquals(listOf("b", "a"), dismissed.map { it.id })
    }
}
