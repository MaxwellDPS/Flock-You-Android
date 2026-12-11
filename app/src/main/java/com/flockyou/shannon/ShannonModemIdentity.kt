package com.flockyou.shannon

/**
 * Names the Samsung Shannon (Exynos) modem of this phone. Pure Kotlin, unit tested in
 * `ShannonModemIdentityTest`.
 *
 * Source of the names: the baseband version string, which the app reads with the public
 * `Build.getRadioVersion()` (the value of `gsm.version.baseband`; it may be null or empty
 * while the radio is off, see the Android reference for `android.os.Build`). On Pixels it
 * starts with the modem model: "g5300..." on the Pixel 8 family (Exynos Modem 5300, from
 * public builds) and "g5400..." on the Pixel 9 family (Exynos Modem 5400, checked on a
 * Pixel 9 Pro XL). Other "g5xxx" prefixes are named the same way but have not been checked
 * on a device.
 *
 * Not used as a source: `ro.hardware.chipname` (earlier versions listed "s5400" for the
 * Pixel 8 and "s6000" for the Pixel 9; neither exists) and the kernel driver directory,
 * which is called s5300 for the 5400 as well.
 */
internal object ShannonModemIdentity {

    private val BASEBAND_PREFIX = Regex("^g(5[0-9]{3})", RegexOption.IGNORE_CASE)

    /**
     * Fallback for when the radio has not reported a version yet: `Build.DEVICE` code names
     * of the phones whose modem is known. Pixel 8 / 8 Pro and the Pixel 9 family only.
     */
    private val MODEM_MODEL_BY_DEVICE = mapOf(
        "shiba" to "5300",
        "husky" to "5300",
        "tokay" to "5400",
        "caiman" to "5400",
        "komodo" to "5400",
        "comet" to "5400"
    )

    /** "5400" for a baseband version such as "g5400x-000000-000000-B-0000000"; null otherwise. */
    fun modelFromBaseband(radioVersion: String?): String? {
        if (radioVersion.isNullOrBlank()) return null
        // A dual-SIM phone can report one version per slot, separated by commas
        return radioVersion.split(',')
            .map { it.trim() }
            .firstNotNullOfOrNull { BASEBAND_PREFIX.find(it)?.groupValues?.get(1) }
    }

    fun modelFromDevice(device: String?): String? =
        device?.trim()?.lowercase()?.let { MODEM_MODEL_BY_DEVICE[it] }

    /** The baseband version wins; the device table is used only when it says nothing. */
    fun modemModel(radioVersion: String?, device: String?): String? =
        modelFromBaseband(radioVersion) ?: modelFromDevice(device)

    /** "Exynos Modem 5400", or null when neither source identifies a Shannon modem. */
    fun modemName(radioVersion: String?, device: String?): String? =
        modemModel(radioVersion, device)?.let { "Exynos Modem $it" }
}
