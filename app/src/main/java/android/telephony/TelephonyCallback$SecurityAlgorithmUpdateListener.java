/*
 * COMPILE-TIME STUB. Not app logic.
 *
 * The real type lives in the Android framework (cellular transparency APIs, @SystemApi,
 * first shipped in the Android 16 line; absent from the public SDK this app compiles against).
 * The app class loader asks the boot class path first, so on a platform that has the real
 * type this stub is never loaded; on older platforms the stub loads but is never used.
 * See com.flockyou.service.telephony.OemSecurityCallback.
 *
 * Signature taken from the AOSP change "Add APIs for notifying cell identifier disclosures,
 * security algorithm updates"; NOT verified against SDK stubs (only android-34 is installed).
 * Must keep its exact name: @Keep stops R8 renaming it.
 */
package android.telephony;

import androidx.annotation.Keep;

/**
 * Stub of {@code TelephonyCallback.SecurityAlgorithmUpdateListener}: the name the AOSP
 * "mobile radio ciphering transparency" documentation uses for the same listener. Shipped
 * alongside the other name because it could not be determined which one the release uses.
 */
@Keep
public interface TelephonyCallback$SecurityAlgorithmUpdateListener {
    void onSecurityAlgorithmsChanged(SecurityAlgorithmUpdate update);
}
