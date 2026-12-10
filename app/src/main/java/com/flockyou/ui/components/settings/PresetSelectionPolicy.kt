package com.flockyou.ui.components.settings

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset

/**
 * What a tap on a protection-preset chip (or the sheet's Confirm) may do. Applying a preset
 * rewrites every pattern set and threshold, so it must never happen by accident.
 */
object PresetSelectionPolicy {

    enum class Action {
        /** Tap on the preset that is already selected: nothing changes. */
        IGNORE,
        /** "Custom" is a label for the user's own setup: mark it, never rewrite anything. */
        MARK_CUSTOM_ONLY,
        /** Replace an untouched preset configuration with another preset. */
        APPLY,
        /** The current configuration is hand-tuned: ask before replacing it. */
        CONFIRM_THEN_APPLY
    }

    fun decide(current: ProtectionPreset, tapped: ProtectionPreset, isCustomized: Boolean): Action = when {
        tapped == current -> Action.IGNORE
        tapped == ProtectionPreset.CUSTOM -> Action.MARK_CUSTOM_ONLY
        isCustomized || current == ProtectionPreset.CUSTOM -> Action.CONFIRM_THEN_APPLY
        else -> Action.APPLY
    }

    /**
     * True when [settings] differ from what their stored preset would set (patterns or
     * thresholds), i.e. applying another preset would discard the user's own changes.
     */
    fun isCustomized(settings: DetectionSettings): Boolean {
        val preset = settings.currentPreset
        if (preset == ProtectionPreset.CUSTOM) return true
        val expected = settings.withPreset(preset)
        return settings.enabledCellularPatterns != expected.enabledCellularPatterns ||
            settings.enabledSatellitePatterns != expected.enabledSatellitePatterns ||
            settings.enabledBlePatterns != expected.enabledBlePatterns ||
            settings.enabledWifiPatterns != expected.enabledWifiPatterns ||
            settings.enabledGnssPatterns != expected.enabledGnssPatterns ||
            settings.enabledRfPatterns != expected.enabledRfPatterns ||
            settings.enabledUltrasonicPatterns != expected.enabledUltrasonicPatterns ||
            settings.cellularThresholds != expected.cellularThresholds ||
            settings.satelliteThresholds != expected.satelliteThresholds ||
            settings.bleThresholds != expected.bleThresholds ||
            settings.wifiThresholds != expected.wifiThresholds ||
            settings.gnssThresholds != expected.gnssThresholds ||
            settings.rfThresholds != expected.rfThresholds ||
            settings.ultrasonicThresholds != expected.ultrasonicThresholds
    }
}
