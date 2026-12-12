package com.flockyou.service

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.flockyou.service.ServiceRunFlags.AUTO_START_ON_BOOT
import com.flockyou.service.ServiceRunFlags.LEGACY_MIGRATED
import com.flockyou.service.ServiceRunFlags.Legacy
import com.flockyou.service.ServiceRunFlags.OEM_DEFAULTS_INITIALIZED
import com.flockyou.service.ServiceRunFlags.SERVICE_ENABLED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRunFlagsTest {

    private fun empty(): Preferences = mutablePreferencesOf()

    @Test
    fun `upgrade keeps scanning restarting after boot when it was running`() {
        val migrated = ServiceRunFlags.withLegacy(empty(), Legacy(serviceEnabled = true, autoStartOnBoot = true))
        assertTrue(ServiceRunFlags.serviceEnabled(migrated, isOemBuild = false))
        assertTrue(ServiceRunFlags.autoStartOnBoot(migrated))
        assertEquals(true, migrated[LEGACY_MIGRATED])
    }

    @Test
    fun `upgrade keeps scanning off when the user had stopped it`() {
        // Also on OEM, whose default is "enabled"
        val migrated = ServiceRunFlags.withLegacy(empty(), Legacy(serviceEnabled = false, oemDefaultsInitialized = true))
        assertFalse(ServiceRunFlags.serviceEnabled(migrated, isOemBuild = true))
        assertFalse(ServiceRunFlags.serviceEnabled(migrated, isOemBuild = false))
        assertEquals(true, migrated[OEM_DEFAULTS_INITIALIZED])
    }

    @Test
    fun `upgrade keeps a disabled start-at-boot setting`() {
        val migrated = ServiceRunFlags.withLegacy(empty(), Legacy(serviceEnabled = true, autoStartOnBoot = false))
        assertFalse(ServiceRunFlags.autoStartOnBoot(migrated))
    }

    @Test
    fun `keys the old file never held keep their build defaults`() {
        val migrated = ServiceRunFlags.withLegacy(empty(), Legacy())
        assertNull(migrated[SERVICE_ENABLED])
        assertNull(migrated[AUTO_START_ON_BOOT])
        assertFalse(ServiceRunFlags.serviceEnabled(migrated, isOemBuild = false))
        assertTrue(ServiceRunFlags.serviceEnabled(migrated, isOemBuild = true))
        assertTrue(ServiceRunFlags.autoStartOnBoot(migrated))
    }

    @Test
    fun `migration runs once and a later stale legacy value is ignored`() {
        val first = ServiceRunFlags.withLegacy(empty(), Legacy(serviceEnabled = true))
        // The user stops scanning (new store), then the other process migrates with the old file
        val stopped = first.toMutablePreferences().also { it[SERVICE_ENABLED] = false }.toPreferences()
        val second = ServiceRunFlags.withLegacy(stopped, Legacy(serviceEnabled = true))
        assertSame(stopped, second)
        assertFalse(ServiceRunFlags.serviceEnabled(second, isOemBuild = true))
    }

    @Test
    fun `migration does not overwrite a value already in the new store`() {
        val current = mutablePreferencesOf().also { it[SERVICE_ENABLED] = false }
        val migrated = ServiceRunFlags.withLegacy(current, Legacy(serviceEnabled = true, autoStartOnBoot = false))
        assertEquals(false, migrated[SERVICE_ENABLED])
        assertEquals(false, migrated[AUTO_START_ON_BOOT])
    }

    @Test
    fun `OEM defaults are applied once and do not revive a user stop`() {
        val first = ServiceRunFlags.withOemDefaults(empty())
        assertTrue(ServiceRunFlags.serviceEnabled(first, isOemBuild = true))
        assertTrue(ServiceRunFlags.autoStartOnBoot(first))

        val stopped = first.toMutablePreferences().also { it[SERVICE_ENABLED] = false }.toPreferences()
        assertSame(stopped, ServiceRunFlags.withOemDefaults(stopped))

        // Defaults already applied by the old version: migrating then initialising changes nothing
        val upgraded = ServiceRunFlags.withLegacy(empty(), Legacy(serviceEnabled = false, oemDefaultsInitialized = true))
        assertSame(upgraded, ServiceRunFlags.withOemDefaults(upgraded))
    }
}
