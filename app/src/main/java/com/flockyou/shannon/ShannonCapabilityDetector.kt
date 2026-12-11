package com.flockyou.shannon

import android.os.Build
import android.util.Log
import com.flockyou.config.OemFeatureFlags
import java.io.File

/**
 * Detects whether the device has a Samsung Shannon modem with an accessible
 * diagnostic interface at /dev/umts_dm0.
 *
 * Shannon modems are used in Google Pixel 6-9 (Tensor SoC with Samsung modem)
 * and Samsung Exynos devices. The diagnostic interface outputs SDM (Samsung
 * Diagnostic Monitor) framed messages containing raw NAS/RRC signaling.
 *
 * Access requires an OEM image that grants the platform app domains read and write
 * access to the character device (SELinux policy and node mode, see
 * oem/SHANNON_INTEGRATION.md): the modem only logs after a client writes the SDM session
 * start commands (see ShannonDiagMonitor).
 */
object ShannonCapabilityDetector {

    private const val TAG = "ShannonCapability"
    private const val DIAG_DEVICE_PATH = "/dev/umts_dm0"

    /**
     * Older fallback: ro.hardware.chipname values. Not checked on a device; the modem is
     * identified from the baseband version first ([ShannonModemIdentity]). The former
     * entries "s5400" (Pixel 8) and "s6000" (Pixel 9) were wrong and are gone: the Pixel 8
     * has an Exynos Modem 5300 and the Pixel 9 a 5400.
     */
    private val SHANNON_CHIPNAMES = setOf(
        "s5123ap",  // Pixel 6/6 Pro (Tensor G1)
        "s5300ap"   // Pixel 7/7 Pro (Tensor G2)
    )

    /** Known platform values indicating Exynos SoC with Shannon modem */
    private val EXYNOS_PLATFORMS = setOf(
        "exynos",
        "exynos5",
        "exynos7",
        "exynos9",
        "exynos990",
        "exynos2100",
        "exynos2200"
    )

    /** Known SoC model values indicating Tensor (Samsung-derived) */
    private val TENSOR_SOC_MODELS = setOf(
        "Tensor",
        "Tensor G2",
        "Tensor G3",
        "Tensor G4"
    )

    /**
     * Result of Shannon modem capability detection.
     */
    enum class ShannonStatus(val displayName: String) {
        /** Feature flag is disabled in this build */
        FEATURE_DISABLED("Feature disabled"),
        /** No Shannon modem detected on this device */
        NO_SHANNON_MODEM("No Shannon modem"),
        /** Shannon modem present but /dev/umts_dm0 does not exist */
        NO_DEVICE_NODE("Device node missing"),
        /** Device node exists but this app may not both read and write it (SELinux or node mode) */
        ACCESS_DENIED("Access denied (read and write access to the node needed)"),
        /** The node exists and the access check for reading and writing passed */
        AVAILABLE("Available")
    }

    /**
     * Result of the node check, from the three facts it looks at. Read access alone is not
     * enough: the modem logs nothing until a client has written the session start commands,
     * so a readable node that cannot be written gives a session that stays silent.
     */
    internal fun nodeStatus(exists: Boolean, canRead: Boolean, canWrite: Boolean): ShannonStatus = when {
        !exists -> ShannonStatus.NO_DEVICE_NODE
        !canRead || !canWrite -> ShannonStatus.ACCESS_DENIED
        else -> ShannonStatus.AVAILABLE
    }

    /**
     * The modem's name ("Exynos Modem 5400"), from the baseband version and, failing that,
     * the device code name. Null when unknown, for example before the radio reports a
     * version on a phone that is not in the fallback table.
     */
    fun modemName(): String? = ShannonModemIdentity.modemName(radioVersion(), Build.DEVICE)

    private fun radioVersion(): String? = try {
        Build.getRadioVersion()
    } catch (e: Exception) {
        null
    }

    /**
     * Detect Shannon modem diagnostic capability.
     * Checks are ordered from cheapest to most expensive.
     */
    fun detect(): ShannonStatus {
        // 1. Feature flag check (compile-time, essentially free)
        if (!OemFeatureFlags.SHANNON_DIAG_ENABLED) {
            Log.d(TAG, "Shannon diagnostics feature flag disabled")
            return ShannonStatus.FEATURE_DISABLED
        }

        // 2. Shannon modem presence check via system properties
        if (!hasShannonModem()) {
            Log.d(TAG, "No Shannon modem detected")
            return ShannonStatus.NO_SHANNON_MODEM
        }

        // 3. Device node and access check.
        //
        // canRead() / canWrite() are access(2) calls: the kernel answers from the node's
        // mode bits and the SELinux read / write permissions for this process. A "no" is
        // reliable and saves opening the node. A "yes" is only a hint: access(2) does not
        // check the SELinux `open` permission, and nothing is opened or written here, so it
        // does not prove that the session start commands will be accepted. The monitor's
        // own open is the real test; when that fails with EACCES it ends in the access
        // denied state with a 30 minute re-check (ShannonReconnectTracker), not a retry loop.
        val deviceNode = File(DIAG_DEVICE_PATH)
        val exists = deviceNode.exists()
        val canRead = exists && deviceNode.canRead()
        val canWrite = exists && deviceNode.canWrite()
        val status = nodeStatus(exists, canRead, canWrite)
        when (status) {
            ShannonStatus.NO_DEVICE_NODE ->
                Log.d(TAG, "Shannon modem present but $DIAG_DEVICE_PATH not found")
            ShannonStatus.ACCESS_DENIED ->
                // Warning level: release builds strip debug lines and this is what a tester needs
                Log.w(TAG, "No read+write access to $DIAG_DEVICE_PATH (read=$canRead write=$canWrite): " +
                    "the image must grant both (SELinux and node mode)")
            else ->
                Log.i(TAG, "Shannon diagnostic interface available at $DIAG_DEVICE_PATH " +
                    "(modem: ${modemName() ?: "unknown"})")
        }
        return status
    }

    /**
     * Check if this device has a Samsung Shannon modem by inspecting system properties.
     */
    private fun hasShannonModem(): Boolean {
        // Baseband version ("g5300..." / "g5400..."), else the device code name
        val modem = modemName()
        if (modem != null) {
            Log.d(TAG, "Shannon modem detected: $modem")
            return true
        }

        // Check ro.hardware.chipname (Pixel Tensor devices)
        val chipname = getSystemProperty("ro.hardware.chipname")
        if (chipname != null && chipname.lowercase() in SHANNON_CHIPNAMES) {
            Log.d(TAG, "Shannon modem detected via chipname: $chipname")
            return true
        }

        // Check ro.board.platform (Samsung Exynos devices)
        val platform = getSystemProperty("ro.board.platform")
        if (platform != null && EXYNOS_PLATFORMS.any { platform.lowercase().startsWith(it) }) {
            Log.d(TAG, "Shannon modem detected via platform: $platform")
            return true
        }

        // Check ro.soc.model (Tensor SoC branding)
        val socModel = getSystemProperty("ro.soc.model")
        if (socModel != null && TENSOR_SOC_MODELS.any { socModel.contains(it, ignoreCase = true) }) {
            Log.d(TAG, "Shannon modem detected via SoC model: $socModel")
            return true
        }

        return false
    }

    /**
     * Read an Android system property via reflection.
     * Uses android.os.SystemProperties which is a hidden API.
     */
    @Suppress("PrivateApi")
    private fun getSystemProperty(key: String): String? {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java)
            val value = method.invoke(null, key) as? String
            if (value.isNullOrBlank()) null else value
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read system property $key: ${e.message}")
            null
        }
    }
}
