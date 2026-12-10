package com.flockyou.integrity

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.TwoGLockout
import com.flockyou.service.telephony.TwoGLockoutPolicy

/** What is known about 2G on this phone. Built by [TwoGExposureChecker]; tests build it directly. */
data class TwoGState(
    val hasTelephony: Boolean,
    val sdkInt: Int,
    /** Allowed-network-types mask for the "Allow 2G" reason; null when it cannot be read (sideload). */
    val enable2gMask: Long? = null,
    /** Radio technologies the modem supports; null or 0 when unknown. */
    val supportedMask: Long? = null,
    /** Whether the phone is on a 2G network right now; null when it cannot be told. */
    val campedOn2g: Boolean? = null
)

enum class TwoGStatus(val summary: String) {
    NO_TELEPHONY("This device has no cellular radio."),
    NOT_SUPPORTED("The modem does not support 2G."),
    DISABLED("2G is switched off."),
    ALLOWED("2G is allowed."),
    UNKNOWN("Whether 2G is allowed cannot be read on this install.")
}

data class TwoGAssessment(val status: TwoGStatus, val findings: List<IntegrityFinding>)

/**
 * 2G exposure. 2G has no mutual authentication and weak or no encryption, so a phone that
 * accepts 2G can be pulled onto a fake base station (IMSI catcher) by jamming or
 * out-shouting the newer networks. Switching 2G off removes that downgrade path.
 *
 * The setting itself is only readable with privileged phone-state access (system / OEM
 * installs). A sideload install reports what it can observe and tells the user where the
 * switch is.
 */
object TwoGExposureClassifier {

    /** Android 12: first release with the "Allow 2G" switch (on radios that support it). */
    const val SDK_WITH_2G_TOGGLE = 31

    private const val WHERE = "Settings > Network & internet > SIMs (or Mobile network) > Allow 2G"

    fun assess(s: TwoGState): TwoGAssessment {
        if (!s.hasTelephony) return TwoGAssessment(TwoGStatus.NO_TELEPHONY, emptyList())

        val findings = ArrayList<IntegrityFinding>()
        if (s.campedOn2g == true) {
            findings += IntegrityFinding(
                id = "2g:camped",
                category = IntegrityCategory.CELLULAR_2G,
                severity = ThreatLevel.HIGH,
                title = "Connected over 2G right now",
                explanation = "The phone is currently on a 2G network. Calls and texts on 2G can be intercepted, and " +
                    "the phone cannot verify that the base station is real. In an area that normally has 4G or 5G " +
                    "this is a sign of a forced downgrade; in a remote area it can simply be the only coverage.",
                advice = "Turn off \"Allow 2G\" ($WHERE) if you have 4G/5G coverage where you live. Emergency calls " +
                    "still work with 2G off. Avoid sensitive calls and SMS until you are back on 4G/5G.",
                settingsTarget = SettingsTarget.MOBILE_NETWORK
            )
        }

        val supported = s.supportedMask?.takeIf { it != 0L }
        val status = when {
            supported != null && supported and TwoGLockoutPolicy.MASK_2G == 0L -> TwoGStatus.NOT_SUPPORTED
            s.enable2gMask == null -> TwoGStatus.UNKNOWN
            s.enable2gMask and TwoGLockoutPolicy.MASK_2G != 0L -> TwoGStatus.ALLOWED
            else -> TwoGStatus.DISABLED
        }

        when (status) {
            TwoGStatus.ALLOWED -> findings += IntegrityFinding(
                id = "2g:allowed",
                category = IntegrityCategory.CELLULAR_2G,
                severity = ThreatLevel.MEDIUM,
                title = "2G is allowed",
                explanation = "The phone will connect to 2G networks. IMSI catchers rely on this: they push phones " +
                    "down to 2G, where there is no way to check the tower and encryption is weak or absent.",
                advice = "Turn off \"Allow 2G\" ($WHERE) unless you depend on 2G coverage. Emergency calls still " +
                    "work with 2G off.",
                settingsTarget = SettingsTarget.MOBILE_NETWORK
            )
            TwoGStatus.UNKNOWN -> findings += if (s.sdkInt >= SDK_WITH_2G_TOGGLE) {
                IntegrityFinding(
                    id = "2g:unverified",
                    category = IntegrityCategory.CELLULAR_2G,
                    severity = ThreatLevel.LOW,
                    title = "Check that 2G is switched off",
                    explanation = "Android only lets system apps read the \"Allow 2G\" setting, so this install " +
                        "cannot tell whether it is on. 2G is the downgrade path IMSI catchers use. Most phones " +
                        "ship with 2G allowed.",
                    advice = "Open $WHERE and turn it off. If there is no such switch, the phone or carrier does not " +
                        "offer it. Dismiss this once you have checked.",
                    settingsTarget = SettingsTarget.MOBILE_NETWORK
                )
            } else {
                IntegrityFinding(
                    id = "2g:no_toggle",
                    category = IntegrityCategory.CELLULAR_2G,
                    severity = ThreatLevel.LOW,
                    title = "This Android version cannot switch 2G off",
                    explanation = "The \"Allow 2G\" switch arrived with Android 12. On this version the phone will " +
                        "accept 2G, which is the downgrade path IMSI catchers use.",
                    advice = "If the mobile network settings offer a \"Preferred network type\", choose an option " +
                        "without 2G (for example LTE only). Otherwise treat calls and SMS as interceptable when the " +
                        "status bar shows 2G, E or G.",
                    settingsTarget = SettingsTarget.MOBILE_NETWORK
                )
            }
            TwoGStatus.DISABLED, TwoGStatus.NOT_SUPPORTED, TwoGStatus.NO_TELEPHONY -> Unit
        }
        return TwoGAssessment(status, findings)
    }
}

/** Reads the 2G state. Read-only: this check never changes the radio setting. */
object TwoGExposureChecker {

    fun state(context: Context): TwoGState {
        val app = context.applicationContext
        val hasTelephony = app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        if (!hasTelephony) return TwoGState(hasTelephony = false, sdkInt = Build.VERSION.SDK_INT)

        // Privileged installs: the same slot the system "Allow 2G" switch writes
        val privileged = TwoGLockout.readEnable2gState(app)
        return TwoGState(
            hasTelephony = true,
            sdkInt = Build.VERSION.SDK_INT,
            enable2gMask = privileged?.first,
            supportedMask = privileged?.second,
            campedOn2g = campedOn2g(app)
        )
    }

    @SuppressLint("MissingPermission") // checked below
    @Suppress("DEPRECATION")
    private fun campedOn2g(context: Context): Boolean? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        return try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return null
            // Voice and data can sit on different technologies; 2G on either one counts
            val types = listOf(tm.dataNetworkType, tm.voiceNetworkType)
            if (types.all { it == TelephonyManager.NETWORK_TYPE_UNKNOWN }) null else types.any { is2g(it) }
        } catch (e: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun is2g(networkType: Int): Boolean = when (networkType) {
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN,
        TelephonyManager.NETWORK_TYPE_GSM -> true
        else -> false
    }
}
