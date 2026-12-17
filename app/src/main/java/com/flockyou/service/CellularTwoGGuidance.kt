package com.flockyou.service

import android.os.Build
import android.util.Log
import com.flockyou.integrity.TwoGExposureChecker
import com.flockyou.integrity.TwoGExposureClassifier
import com.flockyou.integrity.TwoGStatus
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.telephony.TwoGLockout

/**
 * What to tell the user about the system "Allow 2G" setting when the phone was downgraded to
 * 2G. Pure wording; [CellularMonitor.twoGGuidance] reads the state.
 *
 * What can be known:
 *  - The setting exists from Android 12 (API 31) on radios that support it.
 *  - Its value is readable only with READ_PRIVILEGED_PHONE_STATE (system / OEM installs,
 *    Android 13+, TwoGLockout.readEnable2gState). A sideload install is told where the switch
 *    is and that the app cannot see its position; it is never told "2G is on" or "off".
 *  - The value read is the default data SIM's.
 *  - Privileged installs can switch 2G off for a while after a downgrade (TwoGLockout,
 *    opt-in). Whether that happened is written to the cellular timeline when it is applied,
 *    which is after this text is built, so the text only says the feature exists.
 */
internal object TwoGGuidance {
    private const val WHERE = "Settings > Network & internet > SIMs (or Mobile network) > Allow 2G"

    fun text(status: TwoGStatus, sdkInt: Int, lockoutSupported: Boolean): String? = when (status) {
        TwoGStatus.NO_TELEPHONY, TwoGStatus.NOT_SUPPORTED -> null
        TwoGStatus.DISABLED ->
            "2G setting: \"Allow 2G\" reads as switched off for the default data SIM, so that SIM should use 2G " +
                "for emergency calls only. A 2G cell appearing regardless (or on the other SIM) deserves attention."
        TwoGStatus.ALLOWED ->
            "2G setting: \"Allow 2G\" is switched on for the default data SIM. Turn it off under $WHERE unless " +
                "you depend on 2G coverage; emergency calls still work with it off." +
                if (lockoutSupported) {
                    " This install can also switch 2G off by itself for a while after a downgrade, if you " +
                        "enabled \"Temporarily disable 2G after a forced downgrade\" in the cellular settings; " +
                        "the cellular timeline shows when it did."
                } else ""
        TwoGStatus.UNKNOWN -> if (sdkInt >= TwoGExposureClassifier.SDK_WITH_2G_TOGGLE) {
            "2G setting: this install cannot read whether 2G is allowed (Android shows that to system apps " +
                "only). Open $WHERE and turn it off unless you depend on 2G coverage; emergency calls still " +
                "work with it off. Some phones and carriers do not offer the switch."
        } else {
            "2G setting: this Android version has no \"Allow 2G\" switch (it arrived with Android 12). If the " +
                "mobile network settings offer a preferred network type, choose one without 2G."
        }
    }
}

/** Guidance for a downgrade report, from the current state of the phone; null when there is none to give. */
internal fun CellularMonitor.twoGGuidance(): String? = try {
    val state = TwoGExposureChecker.state(context)
    TwoGGuidance.text(
        status = TwoGExposureClassifier.assess(state).status,
        sdkInt = Build.VERSION.SDK_INT,
        lockoutSupported = TwoGLockout.isSupported(context)
    )
} catch (e: Exception) {
    Log.w(TAG, "2G guidance unavailable: ${e.javaClass.simpleName}")
    null
}
