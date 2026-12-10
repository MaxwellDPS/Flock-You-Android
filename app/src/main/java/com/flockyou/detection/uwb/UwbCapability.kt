package com.flockyou.detection.uwb

import android.content.Context
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType

/**
 * Ultra-wideband (UWB) awareness.
 *
 * Two questions, both answerable without any UWB radio use:
 *  1. Does this phone have UWB hardware? ([phoneHasUwb])
 *  2. Is a detected tracker type known to carry UWB? ([trackerUwb], from the tracker
 *     specifications in [DetectionPatterns.trackerSpecifications])
 *
 * What this deliberately does NOT do: range to a detected tracker. UWB ranging on Android
 * (androidx.core.uwb / FiRa) is a two-sided session whose parameters (address, session key,
 * channel) are exchanged out of band with a cooperating, paired device. Apple and Samsung
 * tags only open such a session with their owner's account, so a normal app cannot measure
 * distance or direction to someone else's tag, whether or not the phone has a UWB chip.
 * Locating an unknown tracker therefore has to rely on Bluetooth signal strength.
 */
object UwbCapability {

    /** `PackageManager.FEATURE_UWB`; the constant itself only exists from API 31. */
    private const val FEATURE_UWB = "android.hardware.uwb"

    /** UI text: why the app cannot use UWB against a detected tracker. */
    const val RANGING_LIMITATION =
        "Android does not let an app measure UWB distance to a tag it is not paired with, so " +
            "this app cannot use UWB to find the tracker. Use Bluetooth signal strength instead."

    /** True when the phone reports UWB hardware. Always false below Android 12. */
    fun phoneHasUwb(context: Context): Boolean =
        try {
            context.packageManager.hasSystemFeature(FEATURE_UWB)
        } catch (e: Exception) {
            false
        }

    /** UI text for the phone's own UWB hardware. */
    fun phoneStatusText(phoneHasUwb: Boolean): String =
        if (phoneHasUwb) {
            "This phone has UWB hardware, but it is only usable with devices paired to it."
        } else {
            "This phone has no UWB hardware."
        }

    data class TrackerUwb(
        /** Models of this tracker type that carry UWB, e.g. ["SmartTag+", "SmartTag2"]. */
        val uwbModels: List<String>,
        /** Models of the same type without UWB. */
        val nonUwbModels: List<String>
    ) {
        /** True when every known model of the type has UWB (e.g. AirTag). */
        val allModels: Boolean get() = nonUwbModels.isEmpty()

        /** One sentence for the detail sheet and the LLM context. */
        val summary: String
            get() = if (allModels) {
                "This tracker type has UWB (${uwbModels.joinToString()}): its owner's phone can be " +
                    "guided to it with direction and distance to within centimetres at close range " +
                    "(precision finding)."
            } else {
                "Some models of this tracker type have UWB (${uwbModels.joinToString()}; not " +
                    "${nonUwbModels.joinToString()}). The Bluetooth advertisement does not say which " +
                    "model this is. With a UWB model, the owner's phone can be guided to it with " +
                    "direction and distance at close range (precision finding)."
            }
    }

    /** UWB facts for a tracker device type, or null when no model of that type has UWB. */
    fun trackerUwb(deviceType: DeviceType): TrackerUwb? = trackerUwb(DetectionPatterns.trackerSpecifications[deviceType])

    internal fun trackerUwb(spec: DetectionPatterns.TrackerSpecification?): TrackerUwb? {
        val models = spec?.models ?: return null
        val (uwb, other) = models.partition { it.hasUwb }
        if (uwb.isEmpty()) return null
        return TrackerUwb(uwb.map { it.name }, other.map { it.name })
    }

    /**
     * Lines for a detection's LLM / text context. Empty when the type has no UWB model.
     * [phoneHasUwb] null leaves the phone line out (e.g. where no Context is at hand).
     */
    fun contextLines(deviceType: DeviceType, phoneHasUwb: Boolean? = null): List<String> {
        val uwb = trackerUwb(deviceType) ?: return emptyList()
        return buildList {
            add("UWB: ${uwb.summary}")
            add("UWB limitation: only the tag's owner can use it. $RANGING_LIMITATION")
            if (phoneHasUwb != null) add("Phone UWB hardware: ${if (phoneHasUwb) "present" else "absent"} (does not change the above)")
        }
    }
}
