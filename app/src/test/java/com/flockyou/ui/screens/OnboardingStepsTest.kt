package com.flockyou.ui.screens

import android.Manifest
import com.flockyou.ui.screens.onboarding.detectionMethods
import com.flockyou.ui.screens.onboarding.onboardingTechnicalFields
import com.flockyou.ui.screens.onboarding.OnboardingDiagnostics
import com.flockyou.ui.screens.onboarding.OnboardingPermissionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStepsTest {

    private val fine = Manifest.permission.ACCESS_FINE_LOCATION
    private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    private val background = Manifest.permission.ACCESS_BACKGROUND_LOCATION
    private val btScan = Manifest.permission.BLUETOOTH_SCAN
    private val btConnect = Manifest.permission.BLUETOOTH_CONNECT
    private val nearbyWifi = Manifest.permission.NEARBY_WIFI_DEVICES
    private val phone = Manifest.permission.READ_PHONE_STATE
    private val notifications = Manifest.permission.POST_NOTIFICATIONS
    private val mic = Manifest.permission.RECORD_AUDIO

    private fun grants(vararg granted: String): (String) -> Boolean {
        val set = granted.toSet()
        return { it in set }
    }

    private fun plan(
        sdk: Int,
        isGranted: (String) -> Boolean = grants(),
        feature: Boolean = false,
        setting: Boolean = false
    ) = buildOnboardingPlan(sdk, feature, setting, isGranted)

    // ---- API gating ----

    @Test
    fun `plan on API 26 has location and phone only`() {
        assertEquals(
            listOf(OnboardingStep.LOCATION, OnboardingStep.PHONE_STATE),
            plan(26)
        )
    }

    @Test
    fun `plan on API 29 adds background location`() {
        assertEquals(
            listOf(OnboardingStep.LOCATION, OnboardingStep.PHONE_STATE, OnboardingStep.BACKGROUND_LOCATION),
            plan(29)
        )
    }

    @Test
    fun `plan on API 31 adds bluetooth`() {
        assertEquals(
            listOf(
                OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH, OnboardingStep.PHONE_STATE,
                OnboardingStep.BACKGROUND_LOCATION
            ),
            plan(31)
        )
    }

    @Test
    fun `plan on API 33 and 34 adds nearby wifi and notifications`() {
        val expected = listOf(
            OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH, OnboardingStep.NEARBY_WIFI,
            OnboardingStep.PHONE_STATE, OnboardingStep.NOTIFICATIONS, OnboardingStep.BACKGROUND_LOCATION
        )
        assertEquals(expected, plan(33))
        assertEquals(expected, plan(34))
    }

    @Test
    fun `steps below their min sdk have no permissions and count as granted`() {
        assertTrue(onboardingPermissions(OnboardingStep.BLUETOOTH, 30).isEmpty())
        assertTrue(isStepGranted(OnboardingStep.BLUETOOTH, 30, grants()))
        assertTrue(onboardingPermissions(OnboardingStep.NOTIFICATIONS, 32).isEmpty())
        assertTrue(onboardingPermissions(OnboardingStep.BACKGROUND_LOCATION, 28).isEmpty())
        assertFalse(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, 28, grants(fine)))
    }

    @Test
    fun `permissions per step`() {
        assertEquals(listOf(fine, coarse), onboardingPermissions(OnboardingStep.LOCATION, 34))
        assertEquals(listOf(btScan, btConnect), onboardingPermissions(OnboardingStep.BLUETOOTH, 34))
        assertEquals(listOf(nearbyWifi), onboardingPermissions(OnboardingStep.NEARBY_WIFI, 34))
        assertEquals(listOf(phone), onboardingPermissions(OnboardingStep.PHONE_STATE, 34))
        assertEquals(listOf(notifications), onboardingPermissions(OnboardingStep.NOTIFICATIONS, 34))
        assertEquals(listOf(background), onboardingPermissions(OnboardingStep.BACKGROUND_LOCATION, 34))
        assertEquals(listOf(mic), onboardingPermissions(OnboardingStep.MICROPHONE, 34))
    }

    // ---- Background location ----

    @Test
    fun `background location is never in the foreground location request`() {
        for (sdk in listOf(26, 29, 30, 31, 33, 34)) {
            assertFalse(background in onboardingPermissions(OnboardingStep.LOCATION, sdk))
        }
    }

    @Test
    fun `background location is not applicable without foreground location`() {
        for (sdk in listOf(29, 31, 33, 34)) {
            assertFalse(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, sdk, grants()))
            assertFalse(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, sdk, grants(phone, btScan)))
        }
    }

    @Test
    fun `background location is applicable once coarse or fine is granted`() {
        assertTrue(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, 34, grants(coarse)))
        assertTrue(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, 34, grants(fine)))
        assertFalse(isStepApplicable(OnboardingStep.BACKGROUND_LOCATION, 34, grants(fine, background)))
    }

    @Test
    fun `background location is ordered after location and every foreground step`() {
        val p = plan(34, feature = true, setting = true)
        assertEquals(OnboardingStep.BACKGROUND_LOCATION, p.last())
        assertTrue(p.indexOf(OnboardingStep.LOCATION) < p.indexOf(OnboardingStep.BACKGROUND_LOCATION))
        assertTrue(p.indexOf(OnboardingStep.MICROPHONE) < p.indexOf(OnboardingStep.BACKGROUND_LOCATION))
    }

    @Test
    fun `nextStepIndex skips background location while foreground is denied`() {
        val p = plan(34)
        val bgIndex = p.indexOf(OnboardingStep.BACKGROUND_LOCATION)
        // Everything foreground answered except location (denied).
        val g = grants(btScan, btConnect, nearbyWifi, phone, notifications)
        assertNull(nextStepIndex(p, bgIndex - 1, 34, g))
        assertEquals(bgIndex, nextStepIndex(p, bgIndex - 1, 34, grants(coarse)))
    }

    // ---- Microphone ----

    @Test
    fun `microphone needs feature flag and setting and not granted`() {
        assertFalse(OnboardingStep.MICROPHONE in plan(34, feature = false, setting = false))
        assertFalse(OnboardingStep.MICROPHONE in plan(34, feature = true, setting = false))
        assertFalse(OnboardingStep.MICROPHONE in plan(34, feature = false, setting = true))
        assertTrue(OnboardingStep.MICROPHONE in plan(34, feature = true, setting = true))
        assertFalse(OnboardingStep.MICROPHONE in plan(34, grants(mic), feature = true, setting = true))
    }

    // ---- Granted steps ----

    @Test
    fun `granted steps are left out of the plan`() {
        assertEquals(
            listOf(OnboardingStep.BLUETOOTH, OnboardingStep.NEARBY_WIFI, OnboardingStep.NOTIFICATIONS),
            plan(34, grants(coarse, background, phone))
        )
    }

    @Test
    fun `location step is satisfied by fine or coarse`() {
        assertTrue(isStepGranted(OnboardingStep.LOCATION, 34, grants(fine)))
        assertTrue(isStepGranted(OnboardingStep.LOCATION, 34, grants(coarse)))
        assertFalse(isStepGranted(OnboardingStep.LOCATION, 34, grants(background)))
    }

    @Test
    fun `other steps need all permissions`() {
        assertFalse(isStepGranted(OnboardingStep.BLUETOOTH, 34, grants(btScan)))
        assertTrue(isStepGranted(OnboardingStep.BLUETOOTH, 34, grants(btScan, btConnect)))
    }

    @Test
    fun `everything granted gives an empty plan and no first step`() {
        val all = grants(fine, coarse, background, btScan, btConnect, nearbyWifi, phone, notifications, mic)
        val p = plan(34, all, feature = true, setting = true)
        assertTrue(p.isEmpty())
        assertNull(firstStepIndex(p, 34, all))
    }

    @Test
    fun `plan is stable while grants change and nextStepIndex skips newly granted steps`() {
        val p = plan(34)
        assertEquals(0, firstStepIndex(p, 34, grants()))
        // Location answered (coarse); meanwhile bluetooth and nearby wifi got granted elsewhere.
        val later = grants(coarse, btScan, btConnect, nearbyWifi)
        // The plan computed at open does not change, so "n of m" keeps the same m.
        assertEquals(6, p.size)
        assertEquals(p.indexOf(OnboardingStep.PHONE_STATE), nextStepIndex(p, 0, 34, later))
        assertEquals(1, firstStepIndex(p, 34, grants(fine)))
        assertNull(nextStepIndex(p, p.lastIndex, 34, grants()))
    }

    // ---- Essentials ----

    @Test
    fun `missing essential steps`() {
        assertEquals(listOf(OnboardingStep.LOCATION), missingEssentialSteps(26, grants()))
        assertEquals(listOf(OnboardingStep.LOCATION), missingEssentialSteps(30, grants()))
        assertEquals(
            listOf(OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH),
            missingEssentialSteps(31, grants())
        )
        assertEquals(listOf(OnboardingStep.BLUETOOTH), missingEssentialSteps(34, grants(coarse, btScan)))
        assertTrue(missingEssentialSteps(34, grants(fine, btScan, btConnect)).isEmpty())
        assertTrue(hasEssentialPermissions(30, grants(coarse)))
        assertFalse(hasEssentialPermissions(31, grants(coarse)))
        assertTrue(hasEssentialPermissions(34, grants(fine, btScan, btConnect)))
    }

    // ---- Permanently denied heuristic ----

    @Test
    fun `looksPermanentlyDenied truth table`() {
        val fast = PERMISSION_AUTO_DENY_THRESHOLD_MS - 1
        val slow = PERMISSION_AUTO_DENY_THRESHOLD_MS
        assertTrue(looksPermanentlyDenied(fast, stillDenied = true, shouldShowRationale = false))
        assertFalse(looksPermanentlyDenied(slow, stillDenied = true, shouldShowRationale = false))
        assertFalse(looksPermanentlyDenied(fast, stillDenied = true, shouldShowRationale = true))
        assertFalse(looksPermanentlyDenied(fast, stillDenied = false, shouldShowRationale = false))
        assertFalse(looksPermanentlyDenied(slow, stillDenied = false, shouldShowRationale = true))
        assertFalse(looksPermanentlyDenied(fast, stillDenied = false, shouldShowRationale = true))
        assertFalse(looksPermanentlyDenied(slow, stillDenied = true, shouldShowRationale = true))
        assertFalse(looksPermanentlyDenied(slow, stillDenied = false, shouldShowRationale = false))
    }

    // ---- Back navigation ----

    @Test
    fun `previousStepIndex goes to the closest earlier applicable step`() {
        val p = plan(34)
        val phoneIndex = p.indexOf(OnboardingStep.PHONE_STATE)
        // Bluetooth granted meanwhile: back from phone state skips it.
        assertEquals(
            p.indexOf(OnboardingStep.NEARBY_WIFI),
            previousStepIndex(p, phoneIndex, 34, grants(btScan, btConnect))
        )
        assertEquals(
            p.indexOf(OnboardingStep.LOCATION),
            previousStepIndex(p, phoneIndex, 34, grants(btScan, btConnect, nearbyWifi))
        )
    }

    @Test
    fun `previousStepIndex returns the welcome intro before the first step`() {
        val p = plan(34)
        assertEquals(-1, previousStepIndex(p, 0, 34, grants()))
        assertEquals(-1, previousStepIndex(p, -1, 34, grants()))
        assertEquals(-1, previousStepIndex(emptyList(), 0, 34, grants()))
    }

    @Test
    fun `previousStepIndex from the end check returns the last applicable step`() {
        val p = plan(34)
        assertEquals(p.lastIndex, previousStepIndex(p, p.size, 34, grants(coarse)))
        // Without foreground location, background location is skipped on the way back.
        assertEquals(p.lastIndex - 1, previousStepIndex(p, p.size, 34, grants()))
    }

    // ---- Catalog and technical details ----

    @Test
    fun `every step keeps the detection methods of the old wizard`() {
        val expectedCounts = mapOf(
            OnboardingStep.LOCATION to 3,
            OnboardingStep.BACKGROUND_LOCATION to 1,
            OnboardingStep.BLUETOOTH to 3,
            OnboardingStep.PHONE_STATE to 3,
            OnboardingStep.MICROPHONE to 2,
            OnboardingStep.NOTIFICATIONS to 2,
            OnboardingStep.NEARBY_WIFI to 2
        )
        for (step in OnboardingStep.values()) {
            val methods = step.detectionMethods()
            assertEquals(step.name, expectedCounts.getValue(step), methods.size)
            methods.forEach { method ->
                assertTrue(method.name.isNotBlank())
                assertTrue(method.description.isNotBlank())
                assertTrue(method.devicesDetected.isNotEmpty())
                assertTrue(method.historyInfo.isNotBlank())
                assertTrue(method.nearbyInfo.isNotBlank())
                assertTrue(method.evidenceCollected.isNotEmpty())
            }
        }
    }

    @Test
    fun `technical fields list every permission and the wizard values`() {
        val p = plan(34)
        val states = mapOf(
            btScan to OnboardingPermissionState(btScan, granted = true, shouldShowRationale = false),
            fine to OnboardingPermissionState(fine, granted = false, shouldShowRationale = true)
        )
        val fields = onboardingTechnicalFields(
            p, states,
            OnboardingDiagnostics(
                sdkInt = 34, privilegeMode = "Sideload", ultrasonicFeatureEnabled = true,
                ultrasonicEnabled = false, planPosition = "2 of 6", plan = p,
                permanentlyDenied = setOf(OnboardingStep.LOCATION)
            )
        )
        assertEquals(true, fields["permission.$btScan.granted"])
        assertEquals(true, fields["permission.$fine.shouldShowRationale"])
        assertEquals(31, fields["step.BLUETOOTH.minSdk"])
        assertEquals(true, fields["step.LOCATION.essential"])
        assertEquals(true, fields["step.LOCATION.permanentlyDenied"])
        assertEquals(34, fields["sdkInt"])
        assertEquals("2 of 6", fields["planPosition"])
        assertEquals("Sideload", fields["privilegeMode"])
        assertEquals(false, fields["ultrasonicEnabled"])
    }
}
