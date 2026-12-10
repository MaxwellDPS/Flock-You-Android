package com.flockyou.security

import android.telephony.TelephonyManager
import androidx.work.ExistingWorkPolicy
import com.flockyou.data.SensitiveFieldCipher
import com.flockyou.service.nuke.SimStateReceiver
import com.flockyou.service.nuke.UsbWatchdogReceiver
import com.flockyou.worker.DataRetentionWorker
import com.flockyou.worker.NukeWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class NukeHardeningTest {

    // ---- Finding 157: repeated triggers must not postpone the wipe ----

    @Test
    fun `trigger wipes keep the first deadline`() {
        assertEquals(ExistingWorkPolicy.KEEP, NukeWorker.TRIGGER_WORK_POLICY)
    }

    @Test
    fun `immediate and delayed wipes use separate unique work`() {
        val delayed = NukeWorker.uniqueWorkName(NukeWorker.WORK_NAME_USB, 30)
        val immediate = NukeWorker.uniqueWorkName(NukeWorker.WORK_NAME_USB, 0)
        assertEquals(NukeWorker.WORK_NAME_USB, delayed)
        assertNotEquals(delayed, immediate)
    }

    // ---- Finding 156: SIM state confirmed with TelephonyManager ----

    @Test
    fun `telephony state overrides broadcast extras`() {
        assertEquals(
            TelephonyManager.SIM_STATE_READY,
            SimStateReceiver.resolveSimState(TelephonyManager.SIM_STATE_READY, TelephonyManager.SIM_STATE_ABSENT)
        )
        assertEquals(
            TelephonyManager.SIM_STATE_ABSENT,
            SimStateReceiver.resolveSimState(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_READY)
        )
    }

    @Test
    fun `removal reported while telephony is settling is not missed`() {
        assertEquals(
            TelephonyManager.SIM_STATE_ABSENT,
            SimStateReceiver.resolveSimState(TelephonyManager.SIM_STATE_UNKNOWN, TelephonyManager.SIM_STATE_ABSENT)
        )
        assertEquals(-1, SimStateReceiver.resolveSimState(TelephonyManager.SIM_STATE_UNKNOWN, TelephonyManager.SIM_STATE_READY))
        assertEquals(
            TelephonyManager.SIM_STATE_READY,
            SimStateReceiver.resolveSimState(-1, TelephonyManager.SIM_STATE_READY)
        )
    }

    @Test
    fun `legacy ss extra is mapped`() {
        assertEquals(TelephonyManager.SIM_STATE_ABSENT, SimStateReceiver.stateFromLegacyExtra("ABSENT"))
        assertEquals(TelephonyManager.SIM_STATE_READY, SimStateReceiver.stateFromLegacyExtra("LOADED"))
        assertEquals(-1, SimStateReceiver.stateFromLegacyExtra(null))
    }

    // ---- Finding 172: Android Auto (AOA) is not a data connection ----

    @Test
    fun `accessory mode alone does not trigger`() {
        assertTrue(UsbWatchdogReceiver.isAccessoryOnly(setOf("accessory")))
        assertFalse(UsbWatchdogReceiver.hasDataFunction(setOf("accessory"), dataUnlocked = true))
        assertFalse(UsbWatchdogReceiver.hasDataFunction(setOf("accessory", "audio_source"), dataUnlocked = false))
    }

    @Test
    fun `data functions still trigger, also next to accessory mode`() {
        assertTrue(UsbWatchdogReceiver.hasDataFunction(setOf("mtp"), dataUnlocked = false))
        assertTrue(UsbWatchdogReceiver.hasDataFunction(setOf("accessory", "mtp"), dataUnlocked = false))
        assertTrue(UsbWatchdogReceiver.hasDataFunction(emptySet(), dataUnlocked = true))
        assertFalse(UsbWatchdogReceiver.isAccessoryOnly(setOf("accessory", "adb")))
    }

    // ---- Findings 117 / 223: quarantined database copies ----

    @Test
    fun `quarantine timestamp is parsed from all side files`() {
        assertEquals(1_700_000_000_000L, SecureFileWiper.quarantineTimestamp("flockyou_database_encrypted.unreadable-1700000000000"))
        assertEquals(1_700_000_000_000L, SecureFileWiper.quarantineTimestamp("flockyou_database_encrypted.unreadable-1700000000000-wal"))
        assertNull(SecureFileWiper.quarantineTimestamp("flockyou_database_encrypted"))
        assertNull(SecureFileWiper.quarantineTimestamp("flockyou_database_encrypted-wal"))
    }

    @Test
    fun `only old quarantined copies expire`() {
        val ts = 1_700_000_000_000L
        val name = "flockyou_database_encrypted.unreadable-$ts-shm"
        val week = DataRetentionWorker.QUARANTINE_MAX_AGE_MS
        assertFalse(SecureFileWiper.isExpiredQuarantine(name, ts + week - 1, week))
        assertTrue(SecureFileWiper.isExpiredQuarantine(name, ts + week + 1, week))
        assertFalse(SecureFileWiper.isExpiredQuarantine("flockyou_database_encrypted", ts + 10 * week, week))
    }

    // ---- Finding 76: retention schedule ----

    @Test
    fun `short retention periods are enforced more often`() {
        assertEquals(1L, DataRetentionWorker.repeatIntervalHours(4))
        assertEquals(4L, DataRetentionWorker.repeatIntervalHours(24))
        assertEquals(24L, DataRetentionWorker.repeatIntervalHours(720))
    }

    // ---- Finding 118: protected nuke settings ----

    @Test
    fun `protected field round-trips and is not plaintext`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val secret = """[{"id":"z","name":"Station","latitude":1.5,"longitude":2.5}]"""
        val stored = SensitiveFieldCipher.encryptWith(key, secret)
        assertTrue(SensitiveFieldCipher.isEncrypted(stored))
        assertFalse(stored.contains("Station"))
        assertEquals(secret, SensitiveFieldCipher.decryptWith(key, stored))
        assertNull(SensitiveFieldCipher.decryptWith(key, secret))
    }
}
