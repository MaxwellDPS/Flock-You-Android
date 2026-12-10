package com.flockyou.ui.components.settings

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.ui.components.settings.PresetSelectionPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetSelectionPolicyTest {

    @Test
    fun `tap on the current chip does nothing`() {
        for (p in ProtectionPreset.values()) {
            assertEquals(Action.IGNORE, PresetSelectionPolicy.decide(p, p, isCustomized = true))
            assertEquals(Action.IGNORE, PresetSelectionPolicy.decide(p, p, isCustomized = false))
        }
    }

    @Test
    fun `tap on Custom never rewrites settings`() {
        for (p in ProtectionPreset.values().filter { it != ProtectionPreset.CUSTOM }) {
            assertEquals(Action.MARK_CUSTOM_ONLY, PresetSelectionPolicy.decide(p, ProtectionPreset.CUSTOM, true))
            assertEquals(Action.MARK_CUSTOM_ONLY, PresetSelectionPolicy.decide(p, ProtectionPreset.CUSTOM, false))
        }
    }

    @Test
    fun `replacing a customised configuration asks first`() {
        assertEquals(Action.CONFIRM_THEN_APPLY,
            PresetSelectionPolicy.decide(ProtectionPreset.CUSTOM, ProtectionPreset.BALANCED, isCustomized = true))
        assertEquals(Action.CONFIRM_THEN_APPLY,
            PresetSelectionPolicy.decide(ProtectionPreset.BALANCED, ProtectionPreset.PARANOID, isCustomized = true))
        assertEquals(Action.APPLY,
            PresetSelectionPolicy.decide(ProtectionPreset.BALANCED, ProtectionPreset.PARANOID, isCustomized = false))
    }

    @Test
    fun `isCustomized follows the stored preset`() {
        val balanced = DetectionSettings().withPreset(ProtectionPreset.BALANCED)
        assertFalse(PresetSelectionPolicy.isCustomized(balanced))
        val tweaked = balanced.copy(bleThresholds = balanced.bleThresholds.copy(minRssiForAlert = -95))
        assertTrue(PresetSelectionPolicy.isCustomized(tweaked))
        assertTrue(PresetSelectionPolicy.isCustomized(balanced.copy(currentPreset = ProtectionPreset.CUSTOM)))
    }
}
